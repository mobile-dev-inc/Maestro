package maestro.utils

import okhttp3.internal.platform.BouncyCastlePlatform
import okhttp3.internal.platform.Platform
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider
import java.security.Provider
import java.security.Security
import java.security.cert.CertificateException
import java.util.logging.Level
import java.util.logging.Logger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * Chooses the TLS implementation OkHttp uses, so that it offers the post-quantum hybrid key exchange
 * X25519MLKEM768 (RFC 10024) even on JVMs whose own TLS cannot. That way a recording of today's
 * traffic can't be decrypted later by a quantum computer.
 *
 * The JDK's TLS offers that group itself from Java 27 and 25.0.5 (JEP 527); there this does nothing.
 * On older runtimes it switches OkHttp to Bouncy Castle's TLS provider (BCJSSE), which does. Every
 * OkHttp client in the process follows, including ones Maestro doesn't build, such as PostHog's.
 * Servers that don't offer the group still get a classical handshake, so nothing stops connecting.
 *
 * OkHttp chooses its TLS backend once, the first time it is used, and chooses Bouncy Castle only if
 * "BC" is the most preferred security provider at that moment. So [install] puts BC first, makes
 * OkHttp choose, then puts BC back where it was (the end of the list, normally): the rest of the
 * process keeps the JDK's own providers for hashing, random numbers, key stores and so on.
 *
 * Call [install] before anything in the process uses OkHttp. [HttpClient.build] calls it, and the
 * CLI calls it first thing in `main`. Set [USE_JAVA_TLS_ENV_VAR] to leave the JVM's TLS untouched,
 * for example if a proxy or firewall can't cope with the larger handshake.
 */
object TlsBackend {

    const val HYBRID_GROUP = "X25519MLKEM768"
    const val USE_JAVA_TLS_ENV_VAR = "MAESTRO_USE_JAVA_TLS"

    enum class Outcome {
        /** The JVM's own TLS already offers [HYBRID_GROUP]; nothing was changed. */
        JVM_NATIVE,

        /** OkHttp now uses Bouncy Castle's TLS, which offers [HYBRID_GROUP]. */
        BOUNCY_CASTLE,

        /**
         * [USE_JAVA_TLS_ENV_VAR] is set and the JVM's own TLS lacks [HYBRID_GROUP]; nothing was changed,
         * so connections use classical key exchange only. Callers should tell the user what that costs.
         * (When the JVM's TLS has the group, the variable changes nothing and the outcome is [JVM_NATIVE].)
         */
        JAVA_TLS_WITHOUT_PQC,

        /** Something used OkHttp before [install] ran, so it had already chosen the JVM's TLS. */
        TOO_LATE,
    }

    private val result: Outcome by lazy { decide(System.getenv(USE_JAVA_TLS_ENV_VAR)) }

    /** Idempotent and thread-safe; only the first call does any work. */
    fun install(): Outcome = result

    /**
     * Whether a connection from a client built by [HttpClient.build] has failed partway through
     * its TLS handshake in this process, for a reason other than the server's certificate. With
     * [Outcome.BOUNCY_CASTLE], that is how a proxy or firewall that can't cope with the larger
     * handshake shows up, so callers can point the user at [USE_JAVA_TLS_ENV_VAR]. Certificate
     * failures are left out because Java's own TLS would reject the same certificate.
     */
    @Volatile
    var handshakeFailed: Boolean = false
        private set

    internal fun recordHandshakeFailure(cause: Throwable) {
        if (!isCertificateProblem(cause)) handshakeFailed = true
    }

    internal fun isCertificateProblem(e: Throwable): Boolean =
        generateSequence(e) { it.cause }.take(10).any {
            it is CertificateException || it is SSLPeerUnverifiedException
        }

    internal fun decide(
        useJavaTlsValue: String?,
        jvmOffersHybridGroup: () -> Boolean = ::jvmOffersHybridGroup,
        routeThroughBouncyCastle: () -> Outcome = ::routeOkHttpThroughBouncyCastle,
    ): Outcome = when {
        jvmOffersHybridGroup() -> Outcome.JVM_NATIVE
        isSet(useJavaTlsValue) -> Outcome.JAVA_TLS_WITHOUT_PQC
        else -> routeThroughBouncyCastle()
    }

    internal fun isSet(value: String?): Boolean =
        value != null && value.trim().lowercase() !in setOf("", "0", "false", "no")

    /**
     * Whether the JDK's default TLS offers [HYBRID_GROUP]. `SSLParameters.getNamedGroups` only
     * exists from Java 20, so it is looked up reflectively; before that, the answer is no.
     */
    internal fun jvmOffersHybridGroup(): Boolean = try {
        val context = SSLContext.getInstance("TLS", "SunJSSE").apply { init(null, null, null) }
        val getNamedGroups = SSLParameters::class.java.getMethod("getNamedGroups")
        @Suppress("UNCHECKED_CAST")
        val groups = getNamedGroups.invoke(context.defaultSSLParameters) as Array<String>?
        groups.orEmpty().any { it.equals(HYBRID_GROUP, ignoreCase = true) }
    } catch (e: ReflectiveOperationException) {
        false
    } catch (e: java.security.GeneralSecurityException) {
        false
    }

    /**
     * Bouncy Castle logs through java.util.logging, which nothing routes into Maestro's logging, so
     * its default console handler would print to every run's stderr: a WARNING for each JDK
     * `disabledAlgorithms` entry it can't parse, an INFO per TLS alert. Failures still surface as
     * exceptions. Held in a field because JUL keeps loggers weakly, and a collected one loses its level.
     */
    private val bouncyCastleLogger: Logger = Logger.getLogger("org.bouncycastle")

    private fun routeOkHttpThroughBouncyCastle(): Outcome {
        if (bouncyCastleLogger.level == null) bouncyCastleLogger.level = Level.SEVERE

        val existingBc: Provider? = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
        val bc = existingBc ?: BouncyCastleProvider()
        // 1-based, as Security.insertProviderAt takes it; 0 means "wasn't registered".
        val originalPosition = Security.getProviders().indexOfFirst { it === existingBc } + 1

        if (Security.getProvider("BCJSSE") == null) {
            Security.addProvider(BouncyCastleJsseProvider())
        }

        Security.removeProvider(bc.name)
        Security.insertProviderAt(bc, 1)
        val platform = try {
            Platform.get()
        } finally {
            // BC stays registered (BCJSSE looks ML-KEM up from it), just not ahead of the JDK.
            Security.removeProvider(bc.name)
            if (originalPosition > 0) Security.insertProviderAt(bc, originalPosition) else Security.addProvider(bc)
        }

        return if (platform is BouncyCastlePlatform) Outcome.BOUNCY_CASTLE else Outcome.TOO_LATE
    }
}
