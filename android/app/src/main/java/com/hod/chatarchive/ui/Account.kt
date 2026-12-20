package com.hod.chatarchive.ui

import javax.net.ssl.SSLException
import androidx.compose.material.icons.outlined.QrCodeScanner
import com.journeyapps.barcodescanner.ScanOptions
import com.journeyapps.barcodescanner.ScanContract
import com.hod.chatarchive.ScanActivity
import com.hod.chatarchive.Pairing
import androidx.lifecycle.lifecycleScope
import com.hod.chatarchive.Source
import androidx.compose.material.icons.outlined.PrivacyTip
import com.hod.chatarchive.Texts
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.outlined.Language
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.format.Formatter
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.hod.chatarchive.Api
import com.hod.chatarchive.ApiException
import com.hod.chatarchive.BackupEngine
import com.hod.chatarchive.BackupService
import com.hod.chatarchive.Contacts
import com.hod.chatarchive.Keeper
import com.hod.chatarchive.Offline
import com.hod.chatarchive.Prefs
import com.hod.chatarchive.app
import androidx.compose.material.icons.outlined.OfflinePin
import kotlin.concurrent.thread
import com.hod.chatarchive.R
import com.hod.chatarchive.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keeps passwords and the backup key out of screenshots and the list of recent apps. */
@Composable
fun Secure() {
    val activity = mainActivity
    DisposableEffect(Unit) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity.protectPreview() }
    }
}

internal val ltr @Composable get() =
    MaterialTheme.typography.bodyLarge.merge(TextStyle(textDirection = TextDirection.Ltr, textAlign = TextAlign.Left))

@Composable
fun LoginScreen(home: Home) {
    Secure()
    var server by rememberSaveable { mutableStateOf(home.prefs.server) }
    var name by rememberSaveable { mutableStateOf(home.prefs.username) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    var manual by rememberSaveable { mutableStateOf(false) }

    fun enter(work: () -> Unit) {
        busy = true
        problem = null
        scope.launch {
            problem = withContext(Dispatchers.IO) {
                try {
                    work()
                    runCatching { BackupEngine.refresh(home.prefs, Api(home.prefs)) }
                    null
                } catch (e: ApiException) {
                    when (e.code) {
                        "bad_login" -> tr("שם המשתמש או הסיסמה שגויים, או שהיו יותר מדי ניסיונות.", "Wrong user name or password, or too many attempts.")
                        "bad_code" -> tr("הקוד כבר לא בתוקף. צריך להציג קוד חדש בשרת ולסרוק שוב.", "This code is no longer valid. Show a new code on the server and scan again.")
                        else -> tr("בכתובת הזאת אין שרת ארכיון.", "There is no archive server at this address.")
                    }
                } catch (e: SSLException) {
                    tr("לא ניתן לאמת את ההצפנה של השרת. לשרת ביתי מתחברים בסריקת הקוד שלו.", "The server's encryption could not be verified. To connect to a home server, scan its code.")
                } catch (e: Exception) {
                    tr("אין חיבור לשרת. כדאי לבדוק שהטלפון והשרת באותה רשת.", "No connection to the server. Check that the phone and the server are on the same network.")
                }
            }
            busy = false
            if (problem == null) home.signedIn()
        }
    }

    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        val text = result.contents ?: return@rememberLauncherForActivityResult
        val pairing = Pairing.read(text)
        if (pairing == null) problem = tr("זה לא קוד של Chatich. הקוד מופיע בדף החשבון בשרת.", "This is not a Chatich code. The code is on the server's account page.")
        else enter {
            val (token, user) = Api(pairing.server, null, pairing.pin).pair(pairing.code, Build.MODEL)
            home.prefs.signIn(pairing.server, pairing.pin, user, token)
        }
    }

    fun submit() {
        if (busy) return
        val address = Api.normalize(server)
        if (address == null) {
            problem = tr("הכתובת צריכה להתחיל ב-https://, בלי נתיב בסוף.", "The address must start with https://, with no path at the end.")
            return
        }
        // A server that was paired before keeps its fingerprint; another address starts without one.
        val pin = if (address == home.prefs.server) home.prefs.pin else ""
        enter {
            val user = name.trim().lowercase()
            home.prefs.signIn(address, pin, user, Api(address, null, pin).login(user, password, Build.MODEL))
        }
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(28.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Surface(Modifier.size(88.dp), RoundedCornerShape(26.dp), MaterialTheme.colorScheme.primary) {
            Icon(painterResource(R.drawable.ic_archive), null, Modifier.padding(16.dp), MaterialTheme.colorScheme.onPrimary)
        }
        Spacer(Modifier.height(20.dp))
        Text("Chatich", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(6.dp))
        Text(tr("כל השיחות שלך, שמורות בשרת שלך.", "All your chats, kept on your own server."), color = wa.dim, textAlign = TextAlign.Center)
        Spacer(Modifier.height(28.dp))
        val fill = Modifier.fillMaxWidth()
        Text(
            tr("בשרת, בדף החשבון, לוחצים על \"חיבור טלפון\" וסורקים את הקוד שמופיע.", "On the server's account page, click \"Connect a phone\" and scan the code it shows."),
            fill, wa.dim, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Button(
            {
                scan.launch(
                    ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setCaptureActivity(ScanActivity::class.java)
                        .setBeepEnabled(false).setOrientationLocked(false).setPrompt(tr("מכוונים אל הקוד שבשרת", "Point at the code on the server")),
                )
            },
            fill.heightIn(min = 52.dp), enabled = !busy,
        ) {
            if (busy && !manual) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else {
                Icon(Icons.Outlined.QrCodeScanner, null, Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(tr("סריקת קוד", "Scan code"))
            }
        }
        if (!manual) {
            problem?.let { Text(it, fill.padding(top = 12.dp), MaterialTheme.colorScheme.error) }
            TextButton({ manual = true }, Modifier.padding(top = 8.dp), enabled = !busy) { Text(tr("כניסה עם כתובת וסיסמה", "Sign in with address and password")) }
        } else {
            Spacer(Modifier.height(20.dp))
            OutlinedTextField(
                server, { server = it }, fill, label = { Text(tr("כתובת השרת", "Server address")) }, singleLine = true, textStyle = ltr,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                name, { name = it }, fill, label = { Text(tr("שם משתמש", "User name")) }, singleLine = true, textStyle = ltr,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                password, { password = it }, fill, label = { Text(tr("סיסמה", "Password")) }, singleLine = true, textStyle = ltr,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit() }),
            )
            problem?.let { Text(it, fill.padding(top = 12.dp), MaterialTheme.colorScheme.error) }
            Spacer(Modifier.height(24.dp))
            Button(::submit, fill.heightIn(min = 52.dp), enabled = !busy && server.isNotBlank() && name.isNotBlank() && password.isNotEmpty()) {
                if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else Text(tr("כניסה", "Sign in"))
            }
        }
        Text(
            tr("Chatich היא אפליקציה עצמאית, ואינה קשורה ל-WhatsApp או ל-Meta.", "Chatich is an independent app, not affiliated with WhatsApp or Meta."),
            fill.padding(top = 24.dp), wa.dim, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
        )
    }
}

// -- setup steps ----------------------------------------------------------------------

class Step(
    val icon: ImageVector, val title: String, val why: String, val action: String,
    val skip: (() -> Unit)? = null, val run: () -> Unit,
)

/** What is still missing, in the order to do it. */
@Composable
fun setupSteps(home: Home): List<Step> {
    val activity = mainActivity
    var seen by remember { mutableIntStateOf(0) }
    // Permissions are given in the system's own screens, so look again on every return.
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) seen++ }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) activity.lifecycleScope.launch {
            if (!withContext(Dispatchers.IO) { Source.choose(activity, uri) }) Toast.makeText(
                activity, tr("אין כאן גיבוי של WhatsApp. צריך לבחור את התיקייה WhatsApp.", "There is no WhatsApp backup here. Choose the folder named WhatsApp."), Toast.LENGTH_LONG,
            ).show()
            seen++
        }
    }
    val contacts = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        seen++
        // Android stops showing the question after it was refused twice.
        if (!ok && !activity.shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)) {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(activity)))
        }
    }
    var key by remember { mutableStateOf(false) }
    if (key) KeyDialog(home) { key = false }
    return remember(seen, home.hasKey) {
        buildList {
            if (!Source.chosen(activity)) add(
                Step(
                    Icons.Outlined.Folder, tr("תיקיית WhatsApp", "WhatsApp folder"),
                    tr("בוחרים את התיקייה שתיפתח ולוחצים על \"שימוש בתיקייה הזו\". ההודעות והמדיה שבה יישלחו לשרת שלך. האפליקציה רק קוראת אותה.", "Pick the folder that opens and tap \"Use this folder\". The messages and media in it are sent to your server. The app only reads it."),
                    tr("בחירת התיקייה", "Choose folder"),
                ) { folder.launch(Source.suggestion) }
            )
            if (!home.hasKey) add(
                Step(Icons.Outlined.Key, tr("מפתח הגיבוי", "Backup key"), tr("64 תווים, מהגדרות הגיבוי המוצפן ב-WhatsApp. הוא נשמר בשרת ולא בטלפון.", "64 digits, from the encrypted backup settings in WhatsApp. It is kept on the server, not on the phone."), tr("הזנת המפתח", "Enter the key")) { key = true }
            )
            if (!Contacts.allowed(activity)) add(
                Step(Icons.Outlined.Contacts, tr("אנשי קשר", "Contacts"), tr("כדי להציג שמות במקום מספרים. השמות, המספרים והתמונות של אנשי הקשר יישלחו לשרת שלך, ורק אליו.", "To show names instead of numbers. The names, numbers and pictures of your contacts are sent to your server, and nowhere else."), tr("מתן הרשאה", "Allow")) {
                    contacts.launch(Manifest.permission.READ_CONTACTS)
                }
            )
            if (!home.prefs.batteryAsked && !unrestricted(activity)) add(
                Step(
                    Icons.Outlined.BatterySaver, tr("גיבוי גם כשהאפליקציה סגורה", "Back up while the app is closed"),
                    tr("הטלפון נוטה לעצור אפליקציות ברקע. כדאי לאפשר לגיבוי לרוץ בלי הגבלת סוללה.", "The phone tends to stop apps in the background. It is best to let the backup run without battery limits."), tr("אישור", "Allow"),
                    skip = { home.prefs.batteryAsked = true; seen++ },
                ) {
                    home.prefs.batteryAsked = true
                    askBattery(activity)
                }
            )
        }
    }
}

private fun packageUri(context: Context): Uri = Uri.parse("package:${context.packageName}")

private fun unrestricted(context: Context) =
    context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

/** Opens the list where the user can lift the limit; asking for it directly is reserved for other kinds of apps. */
private fun askBattery(activity: Activity) =
    activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))

private fun clean(key: String) = key.filter { it.isLetterOrDigit() }.lowercase()

@Composable
private fun KeyDialog(home: Home, close: () -> Unit) {
    Secure()
    var key by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun save() {
        val value = clean(key)
        if (!Regex("[0-9a-f]{64}").matches(value)) {
            problem = tr("צריך בדיוק 64 תווים (0-9, a-f). הוזנו ${value.length}.", "Exactly 64 digits are needed (0-9, a-f). You entered ${value.length}.")
            return
        }
        busy = true
        scope.launch {
            problem = withContext(Dispatchers.IO) {
                try {
                    Api(home.prefs).setKey(value)
                    null
                } catch (e: Exception) {
                    Texts.pick(BackupEngine.explain(e))
                }
            }
            busy = false
            if (problem == null) {
                home.prefs.hasKey = true
                close()
            }
        }
    }

    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr("מפתח הגיבוי", "Backup key")) },
        text = {
            Column {
                Text(tr("ב-WhatsApp: הגדרות ← צ'אטים ← גיבוי ← גיבוי מוצפן מקצה לקצה.", "In WhatsApp: Settings → Chats → Chat backup → End-to-end encrypted backup."), color = wa.dim)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    key, { key = it; problem = null }, Modifier.fillMaxWidth(), label = { Text(tr("64 תווים", "64 digits")) }, textStyle = ltr,
                    singleLine = true, isError = problem != null,
                    supportingText = { Text(problem ?: tr("${clean(key).length} מתוך 64", "${clean(key).length} of 64")) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                )
            }
        },
        confirmButton = { TextButton(::save, enabled = !busy) { Text(tr("שמירה", "Save")) } },
        dismissButton = { TextButton(close) { Text(tr("ביטול", "Cancel")) } },
    )
}

// -- settings -------------------------------------------------------------------------

private fun privacy(server: String) = tr(
    "האפליקציה שולחת לשרת שבחרת ($server) את הגיבוי המוצפן של WhatsApp, את קובצי המדיה, את מפתח הגיבוי, ואם אישרת, גם שמות, מספרים ותמונות של אנשי קשר.\n\n" +
        "שום דבר לא נשלח למפתח האפליקציה או לגורם אחר. אין פרסומות ואין מעקב.\n\n" +
        "בטלפון נשמרים רק הצ'אטים האחרונים והתמונות שראית, והם נמחקים ביציאה מהחשבון. מי שמנהל את השרת שולט במה ששמור בו, וכדי למחוק משם צריך לפנות אליו.",
    "The app sends WhatsApp's encrypted backup, the media files, the backup key and, if you allowed it, the names, numbers and pictures of your contacts to the server you chose ($server).\n\n" +
        "Nothing is sent to the developer of the app or to anyone else. There are no ads and no tracking.\n\n" +
        "The phone keeps only recent chats and pictures you viewed, and they are deleted when you sign out. Whoever runs the server controls what is stored there; ask them to delete it.",
)

/** Each language is written in its own words, so that it can be found from the other one. */
private fun languages() = listOf("" to tr("לפי שפת הטלפון", "Same as the phone"), "he" to "עברית", "en" to "English")

@Composable
fun SettingsPage(home: Home) {
    val activity = mainActivity
    val context = LocalContext.current
    val steps = setupSteps(home)
    var key by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var language by remember { mutableStateOf(false) }
    var policy by remember { mutableStateOf(false) }
    var appLock by remember { mutableStateOf(home.prefs.appLock) }

    Scaffold(topBar = { BackBar(home, tr("הגדרות", "Settings")) }) { pad ->
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pad).padding(bottom = 24.dp)) {
            Row(Modifier.padding(20.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Circle(home.prefs.username, false, 60.dp)
                Spacer(Modifier.width(16.dp))
                Column {
                    Text(home.prefs.username, style = MaterialTheme.typography.titleLarge)
                    Text(home.prefs.server.substringAfter("://"), color = wa.dim)
                }
            }
            BackupCard(home)
            if (steps.isNotEmpty()) {
                Section(tr("להשלמת ההגדרה", "Finish setting up"))
                for (s in steps) Line(s.icon, s.title, s.why, s.run)
            }
            Section(tr("פרטיות", "Privacy"))
            val lockText = if (activity.canUnlock) tr("טביעת אצבע או קוד הטלפון בכל פתיחה.", "Fingerprint or the phone's code each time you open it.") else tr("קודם צריך להגדיר נעילת מסך בטלפון.", "Set a screen lock on the phone first.")
            Line(Icons.Outlined.Fingerprint, tr("נעילת האפליקציה", "App lock"), lockText, {
                if (activity.canUnlock) activity.unlock(tr("נעילת האפליקציה", "App lock")) { ok ->
                    if (ok) {
                        appLock = !appLock
                        home.prefs.appLock = appLock
                        activity.protectPreview()
                    }
                }
            }) { Switch(appLock, null, enabled = activity.canUnlock) }
            OfflineLine(home)
            Section(tr("תצוגה", "Display"))
            Line(Icons.Outlined.Language, tr("שפה", "Language"), languages().first { it.first == Texts.choice(context) }.second, { language = true })
            Line(Icons.Outlined.PrivacyTip, tr("מה נשלח ולאן", "What is sent, and where"), null, { policy = true })
            Section(tr("חשבון", "Account"))
            Line(Icons.Outlined.SettingsBackupRestore, tr("שחזור ל-WhatsApp", "Restore to WhatsApp"), tr("לטלפון חדש, או אחרי איפוס.", "For a new phone, or after a reset."), { home.open(RestoreScreen) })
            if (home.hasKey) Line(Icons.Outlined.Visibility, tr("הצגת מפתח הגיבוי", "Show the backup key"), tr("נדרש בזמן שחזור ב-WhatsApp.", "WhatsApp asks for it when restoring."), { shown = true })
            if (home.hasKey) Line(Icons.Outlined.Key, tr("החלפת מפתח הגיבוי", "Replace the backup key"), tr("רק אם יצרת ב-WhatsApp מפתח חדש.", "Only if you created a new key in WhatsApp."), { key = true })
            if (home.prefs.batteryAsked && !unrestricted(activity)) {
                Line(Icons.Outlined.BatterySaver, tr("גיבוי ברקע", "Background backup"), tr("כרגע הטלפון עלול לעצור אותו. לחיצה מסירה את הגבלת הסוללה.", "The phone may stop it at the moment. Tap to remove the battery limit."), { askBattery(activity) })
            }
            Line(Icons.AutoMirrored.Outlined.Logout, tr("יציאה מהחשבון", "Sign out"), tr("מה שכבר נשמר בשרת נשאר שם.", "What is already on the server stays there."), { leaving = true })
            val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
            Text(
                tr("גרסה $version", "Version $version"), Modifier.fillMaxWidth().padding(top = 20.dp), wa.dim,
                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    if (key) KeyDialog(home) { key = false }
    if (shown) ShowKeyDialog(home) { shown = false }
    if (policy) AlertDialog(
        onDismissRequest = { policy = false },
        title = { Text(tr("מה נשלח ולאן", "What is sent, and where")) },
        text = { Text(privacy(home.prefs.server.substringAfter("://")), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton({ policy = false }) { Text(Texts["common.close"]) } },
    )
    if (language) AlertDialog(
        onDismissRequest = { language = false },
        title = { Text(tr("שפה", "Language")) },
        text = {
            val now = Texts.choice(context)
            Column {
                for ((code, name) in languages()) Row(
                    Modifier.fillMaxWidth().selectable(code == now, role = Role.RadioButton) {
                        language = false
                        if (code != now) {
                            Texts.choose(context, code)
                            home.languageChanged()
                            activity.recreate()
                        }
                    }.padding(vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(code == now, null)
                    Text(name, Modifier.padding(start = 14.dp), style = MaterialTheme.typography.bodyLarge)
                }
            }
        },
        confirmButton = { TextButton({ language = false }) { Text(tr("ביטול", "Cancel")) } },
    )
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false },
        title = { Text(tr("לצאת מהחשבון?", "Sign out?")) },
        text = { Text(tr("הגיבוי האוטומטי ייפסק, והצ'אטים יימחקו מהאפליקציה. מה שנשמר בשרת יישאר שם.", "Automatic backup will stop, and the chats will be removed from the app. What is on the server stays there.")) },
        confirmButton = {
            TextButton({
                leaving = false
                val app = context.applicationContext
                home.signOut { Toast.makeText(app, tr("יצאת, אבל השרת לא עודכן כי אין חיבור.", "You are signed out, but the server was not told because there is no connection."), Toast.LENGTH_LONG).show() }
            }) { Text(tr("יציאה", "Sign out"), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton({ leaving = false }) { Text(tr("ביטול", "Cancel")) } },
    )
}

@Composable
private fun BackupCard(home: Home) {
    val context = LocalContext.current
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { BackupService.start(context) }
    val active = home.running || home.processing
    val ready = home.ready
    val bad = home.problem != null && !active && ready
    val uploading = home.backup.totalBytes > 0
    Surface(Modifier.fillMaxWidth().padding(16.dp, 8.dp), RoundedCornerShape(20.dp), MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val icon = if (bad || !ready) Icons.Outlined.CloudOff else if (active) Icons.Outlined.CloudUpload else Icons.Outlined.CloudDone
                Icon(icon, null, Modifier.size(28.dp), if (bad) MaterialTheme.colorScheme.error else if (!ready) wa.dim else MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text(home.status, style = MaterialTheme.typography.titleMedium)
            }
            val detail = when {
                uploading -> tr("${size(context, home.backup.doneBytes)} מתוך ${size(context, home.backup.totalBytes)}", "${size(context, home.backup.doneBytes)} of ${size(context, home.backup.totalBytes)}")
                home.running -> null
                home.processing -> tr("אפשר לסגור את האפליקציה. העיבוד נמשך בשרת.", "You can close the app. The server keeps working.")
                bad -> home.problem
                !ready -> tr("צריך להשלים את ההגדרות שלמטה כדי לגבות.", "Finish the steps below to start backing up.")
                home.skipped > 0 -> tr("${home.skipped} קבצים לא גובו, כי השרת לא תומך בשמות שלהם.", "${home.skipped} files were not backed up, because the server does not support their names.")
                else -> tr("הגיבוי רץ לבד כמה פעמים ביום, ב-Wi-Fi.", "The backup runs by itself a few times a day, on Wi-Fi.")
            }
            if (detail != null) Text(detail, Modifier.padding(top = 8.dp), if (bad) MaterialTheme.colorScheme.error else wa.dim)
            if (active) {
                Spacer(Modifier.height(14.dp))
                if (uploading) LinearProgressIndicator({ home.percent() / 100f }, Modifier.fillMaxWidth(), drawStopIndicator = {})
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(16.dp))
            Button({
                if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS) else BackupService.start(context)
            }, Modifier.fillMaxWidth(), enabled = ready && !active) { Text(tr("גיבוי עכשיו", "Back up now")) }
        }
    }
}

/** Whether all chats are kept on the phone too, and how far copying them got. */
@Composable
private fun OfflineLine(home: Home) {
    val context = LocalContext.current
    val app = context.app
    var on by remember { mutableStateOf(home.prefs.keepOffline) }
    var asking by remember { mutableStateOf(false) }
    var line by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(on) {
        while (true) {
            line = withContext(Dispatchers.IO) { offlineText(context, home.prefs, on) }
            delay(1000)
        }
    }
    Section(tr("בטלפון", "On this phone"))
    Line(Icons.Outlined.OfflinePin, tr("צ'אטים גם בלי חיבור", "Chats without a connection"), line, {
        if (on) {
            asking = true
        } else {
            home.prefs.keepOffline = true
            on = true
            Keeper.start(app)
        }
    }) { Switch(on, null) }
    if (asking) AlertDialog(
        { asking = false },
        title = { Text(tr("למחוק את הצ'אטים מהטלפון?", "Remove the chats from the phone?")) },
        text = { Text(tr("הם יישארו בשרת, וייפתחו רק כשיש אליו חיבור. אפשר להפעיל שוב בכל זמן.", "They stay on the server, and open only when it can be reached. You can turn this on again at any time.")) },
        confirmButton = {
            TextButton({
                asking = false
                on = false
                home.prefs.keepOffline = false
                home.prefs.offlineVersion = 0
                thread(name = "forget") {
                    Keeper.stop()
                    app.archive.offline.forget(app)
                }
            }) { Text(tr("מחיקה", "Remove"), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton({ asking = false }) { Text(tr("ביטול", "Cancel")) } },
    )
}

private fun offlineText(context: Context, prefs: Prefs, on: Boolean): String {
    if (!on) return tr("כבוי. הצ'אטים נפתחים רק כשיש חיבור לשרת.", "Off. Chats open only when the server can be reached.")
    val state = Keeper.state
    val used = size(context, Offline.bytes(context))
    return when {
        state.phase == Keeper.Phase.RUNNING ->
            tr("מעתיק לטלפון: ${state.done} מתוך ${state.total} צ'אטים.", "Copying to the phone: ${state.done} of ${state.total} chats.")
        prefs.lastSuccess > 0 && prefs.offlineVersion == prefs.lastSuccess ->
            tr("כל הצ'אטים נפתחים ונמצאים בחיפוש גם בלי השרת. תופס $used, בלי המדיה, שמוצגת מתיקיית WhatsApp.", "All chats open and can be searched without the server. Uses $used, without the media, which is shown from the WhatsApp folder.")
        state.phase == Keeper.Phase.SERVER_TOO_OLD || Keeper.serverTooOld(prefs) ->
            tr("כדי לשמור את הצ'אטים בטלפון צריך לעדכן את השרת לגרסה 0.7 ומעלה.", "To keep the chats on the phone, the server needs version 0.7 or newer.")
        state.phase == Keeper.Phase.WAITING_FOR_WIFI ->
            tr("ההעתקה תמשיך כשהטלפון יתחבר ל-Wi-Fi.", "Copying continues when the phone is on Wi-Fi.")
        else -> {
            val (kept, complete) = context.app.archive.offline.counts()
            if (kept == 0) tr("ההעתקה תתחיל כשיהיה חיבור לשרת, ב-Wi-Fi.", "Copying starts when the server can be reached, on Wi-Fi.")
            else tr("$complete צ'אטים כבר בטלפון. ההעתקה תמשיך כשיהיה חיבור לשרת.", "$complete chats are on the phone. Copying continues when the server can be reached.")
        }
    }
}

fun size(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)

@Composable
fun Section(title: String) {
    HorizontalDivider(Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Text(title, Modifier.padding(20.dp, 16.dp, 20.dp, 4.dp), MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
}

@Composable
fun Line(icon: ImageVector, title: String, text: String?, run: (() -> Unit)?, end: @Composable () -> Unit = {}) {
    val click = if (run != null) Modifier.clickable(onClick = run) else Modifier
    Row(Modifier.fillMaxWidth().then(click).padding(20.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = wa.dim)
        Spacer(Modifier.width(20.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!text.isNullOrBlank()) Text(text, color = wa.dim, style = MaterialTheme.typography.bodyMedium)
        }
        end()
    }
}
