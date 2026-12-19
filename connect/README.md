# tritspeed Connect (based on TensorFold Connect)

> **Fork note:** In this fork (**tritspeed**, formerly Cinder, `io.hilather.tritspeed`, based on LocalFrontier and using the TensorFold engine), Connect uses its own package name and intent actions so it can install alongside LocalFrontier without intercepting intents meant for LocalFrontier:
> - Package: `io.hilather.tritspeed` (was `io.hilather.cinder` before 2026-12-19)
> - Request access action: `io.hilather.tritspeed.connect.REQUEST_ACCESS`
> - Bind service action: `io.hilather.tritspeed.connect.BIND`
> - API extensions in this fork: optional `reasoning_effort` (`off`, `low`, `high`, `xhigh`) returning `reasoning_content`, optional `dry_multiplier` (`0..2`) and `dry_allowed_length` (`2..64`), and AGPL §13 `source_url` in `GET /v1/models`.

**A 35-billion-parameter model on the phone, as an API.**

TensorFold Connect lets apps and devices use the model running inside [LocalFrontier](https://localfrontier.app),
the on-device chat app built on the [TensorFold](https://github.com/ThinkOffApp/TensorFold) engine. It speaks
the OpenAI chat API, so existing clients and SDKs work by changing one URL. There's no cloud, no account and no API
bill: the questions and answers stay on the phone, or on your own Wi-Fi.

The model is **Qwen4-35B-A3B**: 35 billion parameters, of which about 3 billion are used for each token.

There are two ways in:

| | **Connect** | **Server mode** |
| --- | --- | --- |
| Who asks | Other apps **on the same phone** | Your other devices **on the same Wi-Fi**: laptop, tablet, a second phone |
| Address | `http://127.0.0.1:8765/v1` | `http://<phone's Wi-Fi address>:8765/v1` |
| Key | One per app, given when the user taps Allow | One server key, shown in LocalFrontier |
| Turned on by | The first app that connects | The user, in Settings |
| Platforms | Android | Android; iPhone |

```mermaid
flowchart LR
    subgraph Phone["Phone running LocalFrontier"]
        A["Your app"] -- "127.0.0.1 + app key" --> API["TensorFold Connect<br/>OpenAI-compatible API"]
        API --> M["Qwen4-35B-A3B<br/>on the phone's GPU"]
    end
    L["Laptop / tablet<br/>on the same Wi-Fi"] -- "Wi-Fi + server key<br/>(Server mode)" --> API
    X["Internet / mobile network"] -. "never answered" .-x API
```

> **Status, 13 December 2026.** Connect and Server mode are in LocalFrontier for Android from version 0.4.3
> ([GitHub APK](https://github.com/ThinkOffApp/tensorfold-android/releases) and Google Play testing). On iPhone,
> Connect with Server mode is in the TestFlight build 0.4.4. Both apps are test releases, and the details below may
> still change.

## Try it in one minute (Server mode)

1. In LocalFrontier on Android, open **Settings**, tick **Server mode** and tap **Save**.
   On iPhone, open the **···** menu, then **Connect**, and turn on **Connect** and **Server mode**.
2. LocalFrontier shows the address and key. Copy them to a computer on the same Wi-Fi.
3. Ask:

```bash
curl http://192.168.1.23:8765/v1/chat/completions \
  -H "Authorization: Bearer $KEY" \
  -H "Content-Type: application/json" \
  -d '{"model":"qwen4-35b-a3b","messages":[{"role":"user","content":"Write a haiku about olive trees."}]}'
```

(Use the address LocalFrontier shows. On iPhone the port is `8080`.)

Or with the OpenAI Python SDK, unchanged except for the address and key:

```python
from openai import OpenAI

phone = OpenAI(base_url="http://192.168.1.23:8765/v1", api_key=KEY)

stream = phone.chat.completions.create(
    model="qwen4-35b-a3b",
    messages=[{"role": "user", "content": "Explain mixture-of-experts models in three sentences."}],
    stream=True,
)
for chunk in stream:
    print(chunk.choices[0].delta.content or "", end="", flush=True)
```

Anything that takes an OpenAI-compatible base URL works the same way: editor plugins, notebooks, scripts, agents.

![Server mode on Android: the switch, the address and key, and the notification while it runs](docs/server-mode-android.png)

### What Server mode does

- **Same Wi-Fi only.** It answers a device only when the connection comes from a local-network address **and**
  arrives on the phone's Wi-Fi (or Ethernet) address. It never answers over mobile data or from the internet.
- **Its own key.** Requests without the server key get `401`. **New key** in the same screen cuts off every device
  that has the old one.
- **Runs in the background on Android,** with a notification that shows the address, how many questions it has
  answered and the last answer's speed. On iPhone, iOS doesn't let an app serve the network in the background, so
  LocalFrontier stays open, and the screen stays awake while it's charging.
- **Made for the charger.** While the phone is plugged in, it stays awake and keeps answering with the screen off
  (Android). On battery it lets the phone sleep.
- **Looks after the phone.** When the phone gets too hot, it answers `503` busy until it has cooled down.
- **One question at a time,** shared with the user's own chat. A second request while one is running gets `503`
  busy.

## Connect: let apps on the phone use the model (Android)

Your app asks once. The user taps Allow. From then on your app can send questions to the model on the phone and get
the answers back.

1. **Your app asks.** LocalFrontier shows *"Allow Flight Tracker to use LocalFrontier?"* with your app's real name, as
   Android reports it. No app can pretend to be another.
2. **The user allows.** Your app gets a key of its own, the API address and the model name.
3. **Your app asks questions** through the OpenAI-compatible API on `127.0.0.1`. Only apps on the same phone can reach
   it.

The user can remove any app's access at any time in LocalFrontier > Settings > Connected apps.

### 1. Manifest

```xml
<uses-permission android:name="android.permission.INTERNET" />

<queries>
    <package android:name="app.localfrontier.android" />   <!-- LocalFrontier from Google Play -->
    <package android:name="com.thinkoff.tensorfold" />     <!-- LocalFrontier from the GitHub APK -->
</queries>

<application android:networkSecurityConfig="@xml/tensorfold_connect" ... >
```

`res/xml/tensorfold_connect.xml` allows plain HTTP to the phone itself only:

```xml
<network-security-config>
    <domain-config cleartextTrafficPermitted="true">
        <domain includeSubdomains="false">127.0.0.1</domain>
    </domain-config>
</network-security-config>
```

### 2. Ask for access

LocalFrontier has two package names: `app.localfrontier.android` when it is installed from Google Play, and
`com.thinkoff.tensorfold` when it is installed from the GitHub APK. Use the one that is on the phone:

```kotlin
val LOCALFRONTIER = listOf("app.localfrontier.android", "com.thinkoff.tensorfold")
    .first { packageManager.getLaunchIntentForPackage(it) != null }   // throws if LocalFrontier is not installed

val askAccess = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
    val data = result.data
    if (result.resultCode == Activity.RESULT_OK && data != null) {
        val key = data.getStringExtra("api_key")!!       // this app's own key
        val baseUrl = data.getStringExtra("base_url")!!  // http://127.0.0.1:8765/v1
        val model = data.getStringExtra("model")!!       // qwen4-35b-a3b
        saveConnection(key, baseUrl, model)
    } else {
        // data?.getStringExtra("error") is "denied", or the reason
    }
}

askAccess.launch(Intent("app.localfrontier.connect.REQUEST_ACCESS").setPackage(LOCALFRONTIER))
```

Ask with an activity result, as above: that is how LocalFrontier knows which app is asking.

### 3. Stay bound while you use it

```kotlin
bindService(Intent("app.localfrontier.connect.BIND").setPackage(LOCALFRONTIER), connection, Context.BIND_AUTO_CREATE)
```

The API runs while at least one app is bound (or Server mode is on), and stops when the last one unbinds.

### 4. Ask

```
POST http://127.0.0.1:8765/v1/chat/completions
Authorization: Bearer <api_key>
Content-Type: application/json

{"model": "qwen4-35b-a3b",
 "messages": [{"role": "user", "content": "Summarise this flight's delay history in two sentences: ..."}],
 "stream": true}
```

A plain-Kotlin client with no libraries is in [examples/android](examples/android/ConnectClient.kt).

## API reference

The API follows the [OpenAI chat completions](https://platform.openai.com/docs/api-reference/chat) format.

| Call | Key | Answer |
| --- | --- | --- |
| `GET /health` | no | `200 {"status":"ok"}` |
| `GET /v1/models` | yes | one model, `qwen4-35b-a3b` |
| `POST /v1/chat/completions` | yes | a chat completion, or a stream of chunks with `"stream": true` |

**Request fields used:** `messages` (roles `system`, `user`, `assistant`; text content, as a string or as text
parts), `max_tokens` (or `max_completion_tokens`), `stream`. Other fields are accepted and ignored.

**Answer, without streaming:**

```json
{
  "id": "chatcmpl-...",
  "object": "chat.completion",
  "model": "qwen4-35b-a3b",
  "choices": [{"index": 0, "finish_reason": "stop",
               "message": {"role": "assistant", "content": "Silver leaves at dusk..."}}],
  "usage": {"prompt_tokens": 18, "completion_tokens": 17, "total_tokens": 35}
}
```

**With `"stream": true`:** server-sent events, one `chat.completion.chunk` per piece of text, then `data: [DONE]`.
To cancel, close the connection; the model stops at its next token.

**Limits**

| | Android | iPhone |
| --- | --- | --- |
| Port | `8765` | `8080` |
| `max_tokens` | default 768, at most 2048 | default 768, at most 2048 |
| Long conversations | prompt and reply share 4096 tokens; the oldest turns are left out | each request is answered as a fresh conversation, with the earlier turns quoted |
| Images | not yet (`400`) | not yet (`400`) |
| `temperature` | accepted, not used yet | used |

**Errors**

| Code | Meaning | What to do |
| --- | --- | --- |
| `401` | No key, a wrong key, or the user removed this app's access | Ask for access again, or copy the current server key |
| `503` busy | The model is answering someone else, or the phone is too hot | Retry in a moment |
| `503` not ready | The model isn't downloaded or loaded yet | Open LocalFrontier |
| `400` | Bad request body | The message says why |

With `"stream": true`, an error after the stream has started arrives as an error event followed by `data: [DONE]`.

## Privacy

- **Connect** listens on `127.0.0.1`: only apps on the same phone can reach it.
- **Server mode** answers only devices on the same Wi-Fi that send its key, and never mobile data or the internet.
- Each app has its own key. Removing one app's access doesn't touch the others.
- Questions sent through the API aren't saved in the user's chats, and the phone tools (calendar, timers, notes) are
  not available to API callers.
- No internet connection is needed or used once the model is downloaded.

## For phone makers

LocalFrontier with TensorFold Connect can ship preinstalled, so every app on the phone gets a private, on-device
model behind one permission prompt. Talk to us: info@thinkoff.io

## Licence

The documentation and examples in this folder are MIT-licensed ([LICENSE](LICENSE)). LocalFrontier and the
TensorFold engine have their own licences; see the [Licences](../README.md#licences) section of this repository.
