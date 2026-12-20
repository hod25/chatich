<h1 align="center">Chatich</h1>

<p align="center">
  <strong>Automatic WhatsApp backup from your Android phone to your own server.</strong><br>
  Read and search all your chats in an app, even after you change phones.
</p>

<p align="center">
  <img src="docs/images/chatich-app.png" alt="The Chatich app: chat list, two conversations and settings" width="100%">
  <br><sub>All people and messages in the pictures are invented.</sub>
</p>

> [!WARNING]
> **Early version.** Do not make it your only backup, and keep your own copy of WhatsApp's 64-digit backup key.
> Copying a backup back to a phone is tested. The last step, WhatsApp accepting it, [has not been tried yet](#restoring-to-whatsapp).

## What it does

- **Backs up by itself.** The app sends new messages, photos, videos, voice notes and documents a few times a day, on Wi-Fi.
- **Shows your chats.** Chats, groups, calls, polls, reactions, starred messages and search, in a read-only Android app and in the browser.
- **Works away from home.** The app keeps all your chats on the phone too, so they open and can be searched without the server. Photos and videos come from WhatsApp's own folder, so they take no extra space.
- **Keeps what was deleted.** Media that you delete from the phone stays on the server.
- **Is made for a family.** Everyone has an account and sees only their own chats. The administrator manages users and storage limits.
- **Stays with you.** There is no cloud service, tracking or advertising. The app talks only to your server.
- **Speaks English and Hebrew**, including right-to-left.

## What you need

- A phone with **Android 11 or newer**. There is no iPhone app.
- A computer that is always on, with **Docker**. The server needs little memory, and about as much disk space as your WhatsApp folder, plus some extra.
- **End-to-end encrypted backup** turned on in WhatsApp, with a **64-digit key**: *Settings → Chats → Chat backup → End-to-end encrypted backup*. Choose the 64-digit key, not a password or a passkey, and save it somewhere safe.

## Installation

**1. Start the server**

```bash
curl -o compose.yml https://raw.githubusercontent.com/hod25/chatich/main/docker/server-compose.yml
docker compose -f compose.yml up -d
```

**2. Create your user.** Open `http://<server address>:5080` in a browser. The first user is the administrator.

**3. Install the app.** Download the APK from [Releases](https://github.com/hod25/chatich/releases) on your phone.

**4. Connect.** On the server's page choose **Connect a phone**, and scan the code with the app. The app then asks for WhatsApp's folder and your backup key, and starts the first backup. The first one can take a long time, as it includes all your media.

To use other ports or a folder of your choice, put these in a file named `.env` next to `compose.yml`:

| Setting | Default | Meaning |
|---|---|---|
| `SERVER_DATA` | a Docker volume | Folder for all the data, such as `/mnt/photos/chatich` |
| `SERVER_HOST_PORT` | `5080` | Port for the browser |
| `SERVER_HTTPS_PORT` | `5443` | Encrypted port for phones |
| `PUID`, `PGID` | `1000` | The user that owns the files |
| `TZ` | `Etc/UTC` | Your time zone |

To update, run `docker compose -f compose.yml pull` and then `docker compose -f compose.yml up -d`.

## Security and privacy

- **Whoever controls the server can read the chats on it.** The server needs your backup key to open the backup, and stores both the key and the opened chats unencrypted. Use a server you trust, ideally on an encrypted disk.
- Phones that connect by scanning the code use HTTPS, and accept only the certificate of your server.
- The page on port 5080 is plain HTTP. Use it inside your home network. **Do not open the server to the internet.** To connect from outside, use a VPN such as WireGuard or Tailscale.
- The app asks for access to WhatsApp's folder only, not to all your files. Contacts are optional, and give names to phone numbers.

## Restoring to WhatsApp

In the app: *Settings → Restore to WhatsApp*. It copies the backup and the media to a new phone, shows your key, and explains what to do in WhatsApp.

Tested so far, with invented data in an emulator: every file comes back identical, also after an interruption, and a backup that is already on the phone is never replaced. **Not tested yet: WhatsApp itself accepting the restored backup.** If you try it, please [tell us how it went](https://github.com/hod25/chatich/issues).

## Known limits

- It is for reading only. You cannot send messages, and the chats are as recent as WhatsApp's last backup, which WhatsApp usually makes once a day.
- The copy on the phone takes about 300 MB for a million messages, and can be turned off in the settings. Media that is no longer on the phone opens only from the server. Locked chats are not kept on the phone.
- WhatsApp changes its database from time to time, and an update may be needed after that.
- WhatsApp Business is not tested.

## Feedback

Found a problem, or missing something? [Open an issue](https://github.com/hod25/chatich/issues). **Please remove names, phone numbers, messages and your backup key** from logs and screenshots first.

## Built on

The part that opens and displays WhatsApp backups is [WhatsApp Backup Tools](https://github.com/auanasgheps/whatsapp-backup-tools) by auanasgheps and contributors. Chatich adds the server with users, the Android app, restoring and Hebrew. The original tools still work from this repository, and [their guide is here](docs/whatsapp-backup-tools.md). If you only want to open a backup on your computer, use the original project.

Decryption uses [wa-crypt-tools](https://github.com/ElDavoo/wa-crypt-tools). The idea of a home server with a simple app owes a lot to [Immich](https://immich.app).

AI tools were used extensively in writing the code. An automated test suite covers the server and the archive.

## Development

```bash
pip install -e ".[all]"
pytest tests
wab-server run ./data                 # the server, on http://127.0.0.1:5080

cd android && ./gradlew assembleDebug # the app; needs JDK 17+ and the Android SDK
```

## License

[GPL-3.0](LICENSE), like the original project.

Chatich is an independent project. It is not affiliated with, or endorsed by, WhatsApp or Meta. WhatsApp is a trademark of its owner.
