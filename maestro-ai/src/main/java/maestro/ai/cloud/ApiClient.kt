package maestro.ai.cloud

import io.ktor.client.*
import io.ktor.client.engine.okhttp.*
import io.ktor.client.plugins.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import maestro.utils.HttpClient as MaestroHttpClient
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.seconds

private val logger = LoggerFactory.getLogger(ApiClient::class.java)

@Serializable
data class Defect(
    val category: String,
    val reasoning: String,
)

@Serializable
data class FindDefectsRequest(
    val assertion: String? = null,
    val screen: ByteArray,
)

@Serializable
data class FindDefectsResponse(
    val defects: List<Defect>,
)

@Serializable
data class ExtractTextWithAiRequest(
    val query: String,
    val screen: ByteArray,
)

@Serializable
data class ExtractTextWithAiResponse(
    val text: String,
)

class ApiClient {
    private val baseUrl by lazy {
        System.getenv("MAESTRO_CLOUD_API_URL") ?: "https://api.copilot.mobile.dev"
    }

    private val json = Json { ignoreUnknownKeys = true }

    // OkHttp rather than Ktor's CIO engine: CIO's own TLS stops at TLS 1.2, so it can never use the
    // post-quantum key exchange that MaestroHttpClient sets up (see maestro.utils.TlsBackend).
    val httpClient = HttpClient(OkHttp) {
        engine {
            preconfigured = MaestroHttpClient.build(
                name = "AiApiClient",
                connectTimeout = 10.seconds,
                readTimeout = 60.seconds,
                writeTimeout = 60.seconds,
            )
        }

        install(ContentNegotiation) {
            Json {
                ignoreUnknownKeys = true
            }
        }

        install(HttpTimeout) {
            connectTimeoutMillis = 10000
            socketTimeoutMillis = 60000
            requestTimeoutMillis = 60000
        }
    }

    suspend fun extractTextWithAi(
        apiKey: String,
        query: String,
        screen: ByteArray,
    ): ExtractTextWithAiResponse {
        val url = "$baseUrl/v2/extract-text"

        val response = try {
            val httpResponse = httpClient.post(url) {
                headers {
                    append(HttpHeaders.Authorization, "Bearer $apiKey")
                    append(HttpHeaders.ContentType, ContentType.Application.Json.toString()) // Explicitly set JSON content type
                }
                setBody(json.encodeToString(ExtractTextWithAiRequest(query, screen)))
            }

            val body = httpResponse.bodyAsText()
            if (!httpResponse.status.isSuccess()) {
                logger.error("Failed to complete request to Maestro Cloud: ${httpResponse.status}, $body")
                throw Exception("Failed to complete request to Maestro Cloud: ${httpResponse.status}, $body")
            }

            json.decodeFromString<ExtractTextWithAiResponse>(body)
        } catch (e: SerializationException) {
            logger.error("Failed to parse response from Maestro Cloud", e)
            throw e
        } catch (e: Exception) {
            logger.error("Failed to complete request to Maestro Cloud", e)
            throw e
        }

        return response
    }

    suspend fun findDefects(
        apiKey: String,
        screen: ByteArray,
        assertion: String? = null,
    ): FindDefectsResponse {
        val url = "$baseUrl/v2/find-defects"

        val response = try {
            val httpResponse = httpClient.post(url) {
                headers {
                    append(HttpHeaders.Authorization, "Bearer $apiKey")
                    append(HttpHeaders.ContentType, ContentType.Application.Json.toString()) // Explicitly set JSON content type
                }
                setBody(json.encodeToString(FindDefectsRequest(assertion = assertion, screen = screen)))
            }

            val body = httpResponse.bodyAsText()
            if (!httpResponse.status.isSuccess()) {
                logger.error("Failed to complete request to Maestro Cloud: ${httpResponse.status}, $body")
                throw Exception("Failed to complete request to Maestro Cloud: ${httpResponse.status}, $body")
            }

            json.decodeFromString<FindDefectsResponse>(body)
        } catch (e: SerializationException) {
            logger.error("Failed to parse response from Maestro Cloud", e)
            throw e
        } catch (e: Exception) {
            logger.error("Failed to complete request to Maestro Cloud", e)
            throw e
        }

        return response
    }

}