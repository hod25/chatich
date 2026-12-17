package com.hod.chatarchive.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.hod.chatarchive.Api
import com.hod.chatarchive.ApiException
import com.hod.chatarchive.BackupEngine
import com.hod.chatarchive.BackupService
import com.hod.chatarchive.RestoreEngine
import com.hod.chatarchive.Texts
import com.hod.chatarchive.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private const val READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

/** Brings a backup to a new phone, step by step, up to the point where WhatsApp takes over. */
@Composable
fun RestorePage(home: Home) {
    val context = LocalContext.current
    var versions by remember { mutableStateOf<List<Api.Version>?>(null) }
    var chosen by rememberSaveable { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var key by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(attempt) {
        problem = null
        try {
            versions = withContext(Dispatchers.IO) { Api(home.prefs).versions() }
        } catch (e: Exception) {
            problem = Texts.pick(BackupEngine.explain(e))
        }
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (RestoreEngine.below(uri) == null) {
            problem = tr("נבחרה תיקייה אחרת. צריך ללחוץ על \"שימוש בתיקייה הזו\" מיד כשהמסך נפתח, בתיקייה media.", "That is another folder. Tap \"Use this folder\" as soon as the screen opens, in the folder named media.")
            return@rememberLauncherForActivityResult
        }
        problem = null
        // Kept until the end of the run, which goes on when the app is closed.
        context.contentResolver.takePersistableUriPermission(uri, READ_WRITE)
        BackupService.restore(context, uri, chosen)
    }

    Scaffold(topBar = { BackBar(home, tr("שחזור ל-WhatsApp", "Restore to WhatsApp")) }) { pad ->
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pad).padding(20.dp, 8.dp, 20.dp, 24.dp)) {
            val fill = Modifier.fillMaxWidth()
            if (home.restored == "" && !home.running) {
                Text(tr("הקבצים בטלפון", "The files are on the phone"), style = MaterialTheme.typography.headlineSmall)
                Numbered(1, tr("פותחים את WhatsApp ונרשמים עם אותו מספר טלפון.", "Open WhatsApp and register with the same phone number."))
                Numbered(2, tr("כש-WhatsApp מוצאת גיבוי, לוחצים על \"שחזור\" ולא מדלגים. אחרי דילוג צריך להתקין אותה מחדש כדי לחזור לשלב הזה.", "When WhatsApp finds a backup, tap \"Restore\" and do not skip. After skipping, you have to reinstall it to get this step again."))
                Numbered(3, tr("כשמבקשים מפתח של 64 תווים, מזינים את המפתח שמופיע כאן.", "When asked for the 64-digit key, enter the key shown here."))
                Spacer(Modifier.height(20.dp))
                Button({ key = true }, fill.heightIn(min = 52.dp)) { Text(tr("הצגת המפתח", "Show the key")) }
                return@Column
            }
            Text(
                tr("מחזיר לטלפון הזה את הגיבוי והמדיה מהשרת, כדי ש-WhatsApp תוכל לשחזר מהם את הצ'אטים.", "Brings the backup and the media from the server to this phone, so that WhatsApp can restore your chats from them."),
                color = wa.dim,
            )
            Numbered(1, tr("מתקינים את WhatsApp, ולא פותחים אותה עד שהשחזור מסתיים.", "Install WhatsApp, and do not open it until this has finished."))
            Numbered(2, tr("לוחצים על הכפתור למטה. כשנפתחת התיקייה media, לוחצים על \"שימוש בתיקייה הזו\".", "Tap the button below. When the folder named media opens, tap \"Use this folder\"."))
            Numbered(3, tr("בסיום יופיעו כאן המפתח וההמשך.", "When it ends, the key and the next steps appear here."))
            Text(
                tr("קבצים שכבר נמצאים בטלפון לא משתנים.", "Files that are already on the phone are not changed."),
                Modifier.padding(top = 16.dp), wa.dim, style = MaterialTheme.typography.bodyMedium,
            )
            val found = versions
            if (found != null && found.size > 1) {
                Text(tr("איזה גיבוי?", "Which backup?"), Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleMedium)
                Text(
                    tr("הגיבוי האחרון קטן בהרבה מקודמו, או שהמפתח הוחלף, ולכן נשמר גם הקודם.", "The last backup was much smaller than the one before it, or the key was replaced, so the earlier one was kept too."),
                    color = wa.dim, style = MaterialTheme.typography.bodyMedium,
                )
                val format = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Texts.locale)
                for (v in found) Row(
                    fill.selectable(chosen == v.id, enabled = !home.running, role = Role.RadioButton) { chosen = v.id }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(chosen == v.id, null)
                    Spacer(Modifier.width(12.dp))
                    Text(format.format(Date(v.mtime)) + " · " + size(context, v.size))
                }
            }
            Spacer(Modifier.height(24.dp))
            if (home.running) {
                Text(home.status, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                if (home.backup.totalBytes > 0) {
                    LinearProgressIndicator({ home.percent() / 100f }, fill, drawStopIndicator = {})
                    Text(
                        tr("${size(context, home.backup.doneBytes)} מתוך ${size(context, home.backup.totalBytes)}", "${size(context, home.backup.doneBytes)} of ${size(context, home.backup.totalBytes)}"),
                        Modifier.padding(top = 8.dp), wa.dim,
                    )
                } else LinearProgressIndicator(fill)
                Text(tr("אפשר לצאת מהאפליקציה, זה ימשיך ברקע.", "You can leave the app, this continues in the background."), Modifier.padding(top = 8.dp), wa.dim)
            } else {
                val wrong = problem ?: home.restored?.let(Texts::pick)
                if (wrong != null) Text(wrong, Modifier.padding(bottom = 14.dp), MaterialTheme.colorScheme.error)
                when {
                    found == null -> OutlinedButton({ attempt++ }, fill, enabled = problem != null) { Text(tr("ניסיון נוסף", "Try again")) }
                    found.isEmpty() -> Text(tr("אין עדיין גיבוי בשרת.", "There is no backup on the server yet."), color = wa.dim)
                    else -> Button({ folder.launch(RestoreEngine.suggestion) }, fill.heightIn(min = 52.dp)) { Text(tr("בחירת התיקייה והתחלה", "Choose the folder and start")) }
                }
            }
        }
    }
    if (key) ShowKeyDialog(home, RestoreEngine.version) { key = false }
}

@Composable
private fun Numbered(number: Int, text: String) = Row(Modifier.padding(top = 16.dp)) {
    Text("$number.", Modifier.width(26.dp), MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
}

/** The key, after asking for the password again. Not kept on the phone. */
@Composable
fun ShowKeyDialog(home: Home, version: String = "", close: () -> Unit) {
    Secure()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var key by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun show() {
        busy = true
        problem = null
        scope.launch {
            try {
                key = withContext(Dispatchers.IO) { Api(home.prefs).showKey(password, version) }
            } catch (e: Exception) {
                problem = if (e is ApiException && e.code == "bad_password") tr("הסיסמה שגויה, או שהיו יותר מדי ניסיונות.", "Wrong password, or too many attempts.")
                else Texts.pick(BackupEngine.explain(e))
            }
            busy = false
        }
    }

    val shown = key
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr("מפתח הגיבוי", "Backup key")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (shown == null) {
                    Text(tr("מקלידים את הסיסמה של Chatich כדי לראות אותו.", "Enter your Chatich password to see it."), color = wa.dim)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        password, { password = it }, Modifier.fillMaxWidth(), label = { Text(tr("סיסמה", "Password")) }, textStyle = ltr, singleLine = true,
                        isError = problem != null, supportingText = problem?.let { { Text(it) } }, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                    )
                } else {
                    // Every row reads from left to right, like in WhatsApp.
                    Text(
                        shown.chunked(16).joinToString("\n") { it.chunked(4).joinToString("  ") }, Modifier.fillMaxWidth(),
                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Ltr), textAlign = TextAlign.Center,
                    )
                    Text(
                        tr("כדאי לשמור עותק גם מחוץ לשרת, למשל במנהל סיסמאות.", "Keep a copy outside the server too, such as in a password manager."),
                        Modifier.padding(top = 14.dp), wa.dim,
                    )
                }
            }
        },
        confirmButton = {
            if (shown == null) TextButton(::show, enabled = !busy && password.isNotEmpty()) { Text(tr("הצגה", "Show")) }
            else Button({
                copySecret(context, shown)
                copied = true
            }) { Text(if (copied) tr("הועתק", "Copied") else tr("העתקת המפתח", "Copy the key")) }
        },
        dismissButton = { TextButton(close) { Text(Texts["common.close"]) } },
    )
}

/** Marked as sensitive, so that Android does not show it in the clipboard preview. */
private fun copySecret(context: Context, text: String) {
    val clip = ClipData.newPlainText("", text)
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
