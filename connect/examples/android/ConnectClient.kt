// TensorFold Connect: a minimal client with no libraries. MIT licence.
// Call ask() off the main thread. onPiece gets the answer as it streams in.

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class ConnectClient(private val baseUrl: String, private val key: String) {

    class Busy : Exception("The model is answering another question. Try again in a moment.")
    class NoAccess : Exception("Ask tritspeed for access again.")

    fun ask(messages: JSONArray, maxTokens: Int = 768, onPiece: (String) -> Unit): String {
        val conn = URL("$baseUrl/chat/completions").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Authorization", "Bearer $key")
        conn.setRequestProperty("Content-Type", "application/json")
        val body = JSONObject().put("messages", messages).put("max_tokens", maxTokens).put("stream", true)
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        when (conn.responseCode) {
            401 -> throw NoAccess()
            503 -> throw Busy()
            200 -> {}
            else -> throw IllegalStateException(conn.errorStream?.bufferedReader()?.readText() ?: "HTTP ${conn.responseCode}")
        }
        val answer = StringBuilder()
        conn.inputStream.bufferedReader().useLines { lines ->
            for (line in lines) {
                if (!line.startsWith("data: ")) continue
                val data = line.removePrefix("data: ")
                if (data == "[DONE]") break
                val event = JSONObject(data)
                if (event.has("error")) throw Busy()
                val piece = event.getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("delta").optString("content", "")
                if (piece.isNotEmpty()) {
                    answer.append(piece)
                    onPiece(piece)
                }
            }
        }
        conn.disconnect()   // disconnecting early (cancel) stops the model at its next token
        return answer.toString()
    }
}
