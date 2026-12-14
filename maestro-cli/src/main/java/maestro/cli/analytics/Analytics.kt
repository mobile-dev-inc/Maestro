package maestro.cli.analytics

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.posthog.server.PostHog
import com.posthog.server.PostHogConfig
import com.posthog.server.PostHogInterface
import maestro.cli.api.ApiClient
import maestro.cli.auth.ApiKey
import maestro.cli.util.EnvUtils
import java.io.PrintStream
import java.nio.file.Path
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.String

/**
 * Usage analytics, sent to PostHog. They are the client's: it reports every run of `maestro`, whichever
 * engine does the work, and an engine reports nothing.
 *
 * Nothing here holds a run up. An event is handed to another thread, and what it takes to send one, the
 * PostHog client, a look at the machine, the saved state, is made there when the first event needs it.
 */
object Analytics : AutoCloseable {
    private const val POSTHOG_API_KEY: String = "phc_XKhdIS7opUZiS58vpOqbjzgRLFpi0I6HU2g00hR7CVg"
    private const val POSTHOG_HOST: String = "https://us.i.posthog.com"
    /** Names another host to send to, for a test to stand in for PostHog. */
    private const val POSTHOG_HOST_PROPERTY = "maestro.analytics.host"
    private const val DISABLE_ANALYTICS_ENV_VAR = "MAESTRO_CLI_NO_ANALYTICS"
    private val JSON by lazy { jacksonObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false) }
    private val apiClient by lazy { ApiClient(EnvUtils.BASE_API_URL) }
    private val posthogClient = lazy<PostHogInterface> {
        PostHog.with(
            PostHogConfig.builder(POSTHOG_API_KEY)
                .host(System.getProperty(POSTHOG_HOST_PROPERTY) ?: POSTHOG_HOST)
                .build()
        )
    }
    private val posthog: PostHogInterface by posthogClient

    private val analyticsStatePath: Path = EnvUtils.xdgStateHome().resolve("analytics.json")
    private val analyticsStateManager = AnalyticsStateManager(analyticsStatePath)

    // Simple executor for analytics events
    private val executor = Executors.newCachedThreadPool {
        Executors.defaultThreadFactory().newThread(it).apply { isDaemon = true }
    }

    private val eventDispatcher = EventDispatcher(
        executor = executor,
        isEnabled = { !analyticsDisabledWithEnvVar && analyticsStateManager.getState().enabled },
        readToken = ApiKey::getToken,
        identifyIfNeeded = ::identifyUserIfNeeded,
        readState = analyticsStateManager::getState,
        send = ::sendEvent,
    )

    private val analyticsDisabledWithEnvVar: Boolean
      get() = System.getenv(DISABLE_ANALYTICS_ENV_VAR) != null

    val hasRunBefore: Boolean
        get() = analyticsStateManager.hasRunBefore()

    val uuid: String
        get() = analyticsStateManager.getState().uuid


    /**
     * Super properties to be sent with the event
     */
    private val superProperties by lazy { SuperProperties.create() }

    /**
     * Sanitized representation of the CLI invocation (`maestro <subcommand> --flag value ...`),
     * set once as a run starts via [CommandArgsSanitizer.sanitize]. When non-null, it is merged
     * into every PostHog event's properties under the key `commandStringUsed` by
     * [convertEventToEventData].
     *
     * This gives a queryable signal for which flags are passed, deprecated and legacy ones included,
     * without instrumenting each flag.
     */
    @Volatile
    var commandString: String? = null

    /**
     * Call initially just to inform user and set a default state. The notice goes to [out].
     */
    fun warnAndEnableAnalyticsIfNotDisable(out: PrintStream = System.out) {
        if (hasRunBefore) return
        val analyticsShouldBeEnabled = !analyticsDisabledWithEnvVar
        if (analyticsShouldBeEnabled)
            out.println("Anonymous analytics enabled. To opt out, set $DISABLE_ANALYTICS_ENV_VAR environment variable to any value before running Maestro.\n")
        analyticsStateManager.saveInitialState(granted = analyticsShouldBeEnabled, uuid = uuid)
    }

    /**
     * Identify user in PostHog and update local state.
     *
     * This function:
     * 1. Sends user identification to PostHog analytics
     * 2. Updates local analytics state with user info
     * 3. Tracks login event for analytics
     *
     * Should only be called when user identity changes (login/logout).
     */
    fun identifyAndUpdateState(token: String) {
        try {
            val user = apiClient.getUser(token)
            val org =  apiClient.getOrg(token)

            // Update local state with user info
            val updatedAnalyticsState = analyticsStateManager.updateState(token, user, org)
            val identifyProperties = UserProperties.fromAnalyticsState(updatedAnalyticsState).toMap()

            // Send identification to PostHog
            posthog.identify(analyticsStateManager.getState().uuid, identifyProperties)
            // Track user authentication event
            val isFirstAuth = analyticsStateManager.getState().cachedToken == null
            eventDispatcher.dispatch(UserAuthenticatedEvent(
                isFirstAuth = isFirstAuth,
                authMethod = "oauth"
            ), token)
        } catch (e: Exception) {
            // Analytics failures should never break CLI functionality or show errors to users
        }
    }

    /**
     * Conditionally identify user based on current and cashed token.
     *
     * One event at a time: the events a run starts with are tracked together, and each would otherwise
     * find the token new and identify the user again.
     */
    @Synchronized
    private fun identifyUserIfNeeded(token: String) {
        val cachedToken = analyticsStateManager.getState().cachedToken
        // No identification needed if token is same as cachedToken
        if (!cachedToken.isNullOrEmpty() && (token == cachedToken)) return
        // Else Update identification
        identifyAndUpdateState(token)
    }

    /**
     * Track events asynchronously to prevent blocking CLI operations
     * Use this for important events like authentication, errors, test results, etc.
     * This method is "fire and forget" - apart from reading the token, the work runs in the background
     */
    fun trackEvent(event: PostHogEvent) {
        eventDispatcher.dispatch(event)
    }

    private fun sendEvent(event: PostHogEvent, identityProperties: Map<String, Any>) {
        // Include super properties in each event since PostHog Java client doesn't have register
        val eventData = convertEventToEventData(event)
        val properties =
            eventData.properties +
            superProperties.toMap() +
            identityProperties

        // Send Event
        posthog.capture(
            uuid,
            eventData.eventName,
            properties
        )
    }

    /**
     * Flush pending PostHog events immediately
     * Use this when you need to ensure events are sent before continuing
     */
    fun flush() {
        // Nothing was sent, so there is nothing to flush, and no client to make for it.
        if (!posthogClient.isInitialized()) return
        try {
            posthog.flush()
        } catch (e: Exception) {
            // Analytics failures should never break CLI functionality or show errors to users
        }
    }

    /**
     * Convert a PostHogEvent to EventData with eventName and properties separated
     * This allows for clean destructuring in the calling code
     */
    private fun convertEventToEventData(event: PostHogEvent): EventData {
        return try {
            // Use Jackson to convert the data class to a Map
            val jsonString = JSON.writeValueAsString(event)
            val eventMap = JSON.readValue(jsonString, Map::class.java) as Map<String, Any>

            // Extract the name and create properties without it
            val eventName = event.name
            val baseProperties = eventMap.filterKeys { it != "name" }

            // Merge the sanitized CLI invocation as a super-property on every event so we have
            // a queryable signal for deprecated/legacy flag usage without per-flag instrumentation.
            val properties = commandString?.let { baseProperties + ("commandStringUsed" to it) }
                ?: baseProperties

            EventData(eventName, properties)
        } catch (e: Exception) {
            // Analytics failures should never break CLI functionality or show errors to users
            EventData(event.name, mapOf())
        }
    }

   /**
    * Close and cleanup resources
    * Ensures pending analytics events are sent before shutdown
    */
    override fun close() {
        // First, let tracked events reach PostHog's queue: flushing before this loses them
        try {
            executor.shutdown()
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                // Analytics failures should never break CLI functionality or show errors to users
                executor.shutdownNow()
            }
        } catch (e: InterruptedException) {
            executor.shutdownNow()
            Thread.currentThread().interrupt()
        }

        // Then flush pending PostHog events
        flush()

        // Now shutdown PostHog to cleanup resources
        if (!posthogClient.isInitialized()) return
        try {
            posthog.close()
        } catch (e: Exception) {
            // Analytics failures should never break CLI functionality or show errors to users
        }
    }
}

/**
 * Data class to hold event name and properties for destructuring
 */
data class EventData(
    val eventName: String,
    val properties: Map<String, Any>
)

internal class EventDispatcher(
    private val executor: Executor,
    private val isEnabled: () -> Boolean,
    private val readToken: () -> String?,
    private val identifyIfNeeded: (String) -> Unit,
    private val readState: () -> AnalyticsState,
    private val send: (PostHogEvent, Map<String, Any>) -> Unit,
) {
    /**
     * [token] defaults to a read on the caller's thread: `maestro logout` deletes it right after
     * tracking, and its events must still count as logged in.
     */
    fun dispatch(event: PostHogEvent, token: String? = readTokenSafely()) {
        executor.execute {
            try {
                if (!isEnabled()) return@execute

                token?.let(identifyIfNeeded)
                send(event, identityProperties(readState(), token))
            } catch (e: Throwable) {
                // Analytics failures should never break CLI functionality
            }
        }
    }

    private fun readTokenSafely(): String? = try {
        readToken()
    } catch (e: Exception) {
        null
    }
}

/**
 * Properties that tie an event to a person. Having a token is what makes the user logged in:
 * logout leaves the user and org in [state], and a failed identify may not have written them.
 * Events without a token get no person profile and no company group.
 */
private fun identityProperties(state: AnalyticsState, token: String?): Map<String, Any> {
    val userProperties = UserProperties.fromAnalyticsState(state).toMap()
    if (token.isNullOrBlank()) return userProperties + ("\$process_person_profile" to false)

    val groupProperties = state.orgId?.let { orgId ->
        mapOf("\$groups" to mapOf("company" to orgId))
    } ?: emptyMap()
    return userProperties + groupProperties
}
