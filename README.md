# MeetNotes

A free, private meeting notetaker that you host yourself. Press **Record** on your Android phone. When you stop, the audio goes to **your own server**, which writes:

- the **minutes**: executive summary, key points, decisions, action items and open questions
- the full timestamped **transcript**

English and Spanish are detected automatically.

```
MeetNotes app (Android) ──Tailscale, end-to-end encrypted──▶ your server (Oracle Cloud Always Free)
  records, queues, notifies        ◀── minutes + transcript ──   faster-whisper ▶ Ollama
```

## Privacy by design

- **No third parties.** The phone talks only to your server, over [Tailscale](https://tailscale.com) (WireGuard, end-to-end encrypted). The server listens on `127.0.0.1`, and Tailscale Serve publishes it over HTTPS inside your private tailnet. Nothing is exposed to the internet.
- **Local AI.** [faster-whisper](https://github.com/SYSTRAN/faster-whisper) and [Ollama](https://ollama.com) run on the server, and no data is sent to any AI service.
- **Almost zero retention on the server.** The audio is deleted as soon as it's transcribed. Once the app has downloaded the minutes and transcript, it deletes the meeting from the server. A 7-day clean-up is the safety net.
- **The phone keeps it private too.** Everything lives in the app's private storage and is excluded from cloud backups. There are no analytics, no ads, and no push services: the app checks your server itself.

## Repository layout

| Path | What |
|---|---|
| `app/` | Server: FastAPI app, job queue, Whisper + Ollama pipeline, and a small web app for use from a PC |
| `android/` | The MeetNotes Android app (Kotlin, Jetpack Compose) |
| `.github/workflows/android.yml` | Builds and signs the APK and publishes it as a GitHub Release |
| `install.sh`, `update.sh`, `docker-compose.yml`, `server-settings.example` | Server set-up |
| `tests/` | Server tests |

## Set-up

Step-by-step guide (Spanish): [INSTALACION.md](INSTALACION.md).

## Android app features

- One-tap recording that keeps going with the screen off. Mono, 16 kHz Opus at 16, 24 or 32 kbps (about 7–14 MB per hour).
- Recordings are never lost. They wait on the phone and upload through a background queue that survives restarts. Uploads are idempotent, so a retry never creates a duplicate.
- **Upload over Wi-Fi only, or Wi-Fi and mobile data**: your choice.
- Context and language can be set for each meeting.
- A notification appears when the notes are ready. The minutes and transcript are viewable and shareable in the app.
- Choose how long the audio stays on the phone: always, 30 days, or delete once uploaded.
- **Share → MeetNotes** imports recordings made with other apps.

## Tests

```bash
pip install -r app/requirements.txt
python -m unittest discover tests
```
