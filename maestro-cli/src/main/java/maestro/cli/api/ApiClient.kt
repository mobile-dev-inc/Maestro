package maestro.cli.api

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import maestro.cli.analytics.Analytics
import maestro.cli.util.EnvUtils
import maestro.utils.HttpClient
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.time.Duration.Companion.minutes

/**
 * The Maestro Cloud API, as far as the client calls it so far: signing in, who a token belongs to, and the
 * devices the cloud has. The engine has the rest, which comes here with the commands that use it.
 */
class ApiClient(
    private val baseUrl: String,
) {

    private val client = HttpClient.build(
        name = "ApiClient",
        readTimeout = 5.minutes,
        writeTimeout = 5.minutes,
        protocols = listOf(Protocol.HTTP_1_1),
        interceptors = listOf(SystemInformationInterceptor()),
    )

    fun getAuthUrl(port: String): String {
        return "$baseUrl/v2/maestroLogin/authUrl?port=$port"
    }

    fun exchangeToken(code: String): String {
        val requestBody = code.toRequestBody("text/plain".toMediaType())

        val request = Request.Builder()
            .url("$baseUrl/v2/maestroLogin/exchange")
            .post(requestBody)
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val responseBody = response.body?.string()
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code}: ${response.message}\nBody: $responseBody")
                }
                return responseBody ?: throw IOException("Empty response body")
            }
        } catch (e: Exception) {
            throw IOException("${e.message}", e)
        }
    }

    fun listCloudDevices(): Map<String, Map<String, List<String>>> {
        val request = Request.Builder()
            .url("$baseUrl/v2/device/list")
            .get()
            .build()

        val response = try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            throw ApiException(statusCode = null)
        }

        response.use {
            if (!response.isSuccessful) throw ApiException(statusCode = response.code)
            return JSON.readValue(response.body?.bytes(), object : TypeReference<Map<String, Map<String, List<String>>>>() {})
        }
    }

    fun getUser(authToken: String): UserResponse {
        val baseUrl = "$baseUrl/v2/maestro-studio/user"

        val request = Request.Builder()
          .header("Authorization", "Bearer $authToken")
          .url(baseUrl)
          .get()
          .build()

        val response = try {
          client.newCall(request).execute()
        } catch (e: IOException) {
          throw ApiException(statusCode = null)
        }

        response.use {
            if (!response.isSuccessful) {
                throw ApiException(
                  statusCode = response.code
                )
            }
            val responseBody = response.body?.string()
            return JSON.readValue(responseBody, UserResponse::class.java)
        }
    }

    fun getOrg(authToken: String): OrgResponse {
        val baseUrl = "$baseUrl/v2/maestro-studio/org"

        val request = Request.Builder()
            .header("Authorization", "Bearer $authToken")
            .url(baseUrl)
            .get()
            .build()

        val response = try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            throw ApiException(statusCode = null)
        }

        response.use {
            if (!response.isSuccessful) {
                throw ApiException(
                    statusCode = response.code
                )
            }
            val responseBody = response.body?.string()
            return JSON.readValue(responseBody, OrgResponse::class.java)
        }
    }

    data class ApiException(
        val statusCode: Int?,
    ) : Exception("Request failed. Status code: $statusCode")

    companion object {
        private val JSON = jacksonObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
    }
}

data class UserResponse(
  val id: String,
  val email: String,
  val firstName: String?,
  val lastName: String?,
  val status: String,
  val role: String,
  val workOSOrgId: String,
) {
  val name: String
    get() = when {
      !firstName.isNullOrBlank() && !lastName.isNullOrBlank() -> "$firstName $lastName"
      !firstName.isNullOrBlank() -> firstName!!
      !lastName.isNullOrBlank() -> lastName!!
      else -> email
    }
}

data class OrgResponse(
  val id: String,
  val name: String,
  val quota: Map<String, Map<String, Number>>?,
  val metadata: Map<String, String>?,
  val workOSOrgId: String?,
)

class SystemInformationInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val newRequest = chain.request().newBuilder()
            .header("X-UUID", Analytics.uuid)
            .header("X-VERSION", EnvUtils.CLI_VERSION.toString())
            .header("X-OS", EnvUtils.OS_NAME)
            .header("X-OSARCH", EnvUtils.OS_ARCH)
            .build()

        return chain.proceed(newRequest)
    }
}
