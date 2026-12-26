package com.zubairiz.wifaq

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.material3.TextFieldDefaults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar

private const val API = "https://api.wifaqresult.com"

// Marhala name -> class number (official site mapping).
private val MARHALAS = linkedMapOf(
    "তাকমীল" to 1,
    "ফযীলত" to 2,
    "সানাবিয়া উলিয়া" to 3,
    "সানাবিয়া" to 4,
    "মুতাওয়াসসিতা" to 5,
    "ইবতিদাইয়া" to 6,
    "তাহফিজুল কুরআন" to 7,
    "ইলমুত তাজবীদ ওয়াল কিরাআত" to 8,
)

private val YEARS: List<Int> = run {
    val now = Calendar.getInstance().get(Calendar.YEAR)
    (now + 1 downTo 2019).toList()
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF00695C))) {
                Surface(Modifier.fillMaxSize()) { FinderScreen() }
            }
        }
    }
}

// ---------- networking / logic ----------

private fun httpGetJson(urlStr: String): JSONObject? {
    var conn: HttpURLConnection? = null
    return try {
        conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 25000
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Android) WifaqFinder/1.0"
            )
            setRequestProperty("Accept", "application/json")
        }
        if (conn.responseCode in 200..299) {
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            JSONObject(text)
        } else null
    } catch (_: Exception) {
        null
    } finally {
        conn?.disconnect()
    }
}

private fun resultUrl(ilhak: String, cls: Int, year: Int, mobile: String?): String {
    val b = Uri.parse("$API/madrasha-result").buildUpon()
        .appendQueryParameter("melhaq", ilhak)
        .appendQueryParameter("class", cls.toString())
        .appendQueryParameter("years", year.toString())
    if (mobile != null) b.appendQueryParameter("mobile", mobile)
    return b.build().toString()
}

private fun validationUrl(ilhak: String, cls: Int, year: Int): String =
    Uri.parse("$API/madrasha-validation").buildUpon()
        .appendQueryParameter("melhaq", ilhak)
        .appendQueryParameter("class", cls.toString())
        .appendQueryParameter("years", year.toString())
        .build().toString()

private fun hasData(obj: JSONObject?): Boolean {
    val d = obj?.opt("data") ?: return false
    return when (d) {
        is JSONArray -> d.length() > 0
        is String -> d.isNotBlank()
        is JSONObject -> d.length() > 0
        else -> true
    }
}

private fun summarize(obj: JSONObject, selectedMarhala: String): String {
    val d = obj.optJSONArray("data") ?: return obj.toString(2)
    if (d.length() == 0) return "No data."
    val first = d.optJSONObject(0) ?: return obj.toString(2)
    val name = first.optString("madrasha_bn").ifBlank { first.optString("madrasha") }
    val apiMarhala = first.optString("class").ifBlank { selectedMarhala }
    val year = first.optString("years")
    val mobiles = LinkedHashSet<String>()
    for (i in 0 until d.length()) {
        val m = d.optJSONObject(i)?.optString("mobile").orEmpty()
        if (m.isNotBlank()) mobiles.add(m)
    }
    return buildString {
        if (name.isNotBlank()) appendLine("মাদরাসা: $name")
        appendLine("মারহালা: $apiMarhala  (you sent $selectedMarhala)")
        appendLine("বর্ষ: $year    শিক্ষার্থী: ${d.length()}")
        if (mobiles.isNotEmpty()) appendLine("মোবাইল: ${mobiles.joinToString(", ")}")
    }.trim()
}

// ---------- UI ----------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FinderScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("wifaq", 0) }
    val scope = rememberCoroutineScope()

    var year by remember { mutableStateOf(YEARS.first()) }
    var marhala by remember { mutableStateOf("ইবতিদাইয়া") }
    var ilhak by remember { mutableStateOf("") }
    var history by remember {
        mutableStateOf(
            (prefs.getString("history", "") ?: "")
                .split("\n").filter { it.isNotBlank() }
        )
    }

    var running by remember { mutableStateOf(false) }
    var cancel by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var status by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var ok by remember { mutableStateOf(true) }

    fun saveHistory(n: String) {
        val v = n.trim()
        if (v.isEmpty()) return
        val list = (listOf(v) + history.filter { it != v }).take(20)
        history = list
        prefs.edit().putString("history", list.joinToString("\n")).apply()
    }

    fun run() {
        val il = ilhak.trim()
        if (il.isEmpty()) {
            ok = false; result = "ইলহাক নম্বর দিন।"; return
        }
        val cls = MARHALAS[marhala] ?: 6
        running = true; cancel = false; progress = 0f; result = ""; status = "ফলাফল আনা হচ্ছে..."

        scope.launch {
            try {
                // 1) Direct result (no mobile) works for open years.
                val direct = withContext(Dispatchers.IO) { httpGetJson(resultUrl(il, cls, year, null)) }
                if (hasData(direct)) {
                    saveHistory(il); ok = true; result = summarize(direct!!, marhala); return@launch
                }

                // 2) Validation + brute-force the masked mobile.
                status = "মোবাইল যাচাই করা হচ্ছে..."
                val validation = withContext(Dispatchers.IO) { httpGetJson(validationUrl(il, cls, year)) }
                if (validation == null) {
                    ok = false; result = "সার্ভারে পৌঁছানো যায়নি। ইন্টারনেট দেখুন।"; return@launch
                }
                val m = Regex("([0-9]{6,})(X+)").find(validation.toString())
                if (m == null) {
                    ok = false; result = "এই তথ্যে কোনো ফলাফল পাওয়া যায়নি।"; return@launch
                }
                val prefix = m.groupValues[1]
                val maskLen = m.groupValues[2].length
                val maxN = Math.pow(10.0, maskLen.toDouble()).toInt() - 1
                for (i in 0..maxN) {
                    if (cancel) { ok = false; result = "বাতিল করা হয়েছে।"; return@launch }
                    val suffix = i.toString().padStart(maskLen, '0')
                    val mobile = "$prefix$suffix"
                    progress = (i + 1f) / (maxN + 1f)
                    status = "চেষ্টা: $mobile"
                    val resp = withContext(Dispatchers.IO) { httpGetJson(resultUrl(il, cls, year, mobile)) }
                    if (hasData(resp)) {
                        saveHistory(il); ok = true
                        result = "মোবাইল: $mobile\n\n" + summarize(resp!!, marhala); return@launch
                    }
                }
                ok = false; result = "সব সংখ্যা চেষ্টা করেও ফলাফল পাওয়া যায়নি।"
            } finally {
                running = false; status = ""
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text("মাদরাসা ফলাফল", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(16.dp))

        // Year
        var yExp by remember { mutableStateOf(false) }
        ExposedDropdownMenuBox(expanded = yExp, onExpandedChange = { if (!running) yExp = it }) {
            OutlinedTextField(
                value = year.toString(), onValueChange = {}, readOnly = true,
                label = { Text("বর্ষ (Year)") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(yExp) },
                modifier = Modifier.menuAnchor().fillMaxWidth(),
            )
            ExposedDropdownMenu(expanded = yExp, onDismissRequest = { yExp = false }) {
                YEARS.forEach { y ->
                    DropdownMenuItem(text = { Text(y.toString()) }, onClick = { year = y; yExp = false })
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        // Marhala
        var mExp by remember { mutableStateOf(false) }
        ExposedDropdownMenuBox(expanded = mExp, onExpandedChange = { if (!running) mExp = it }) {
            OutlinedTextField(
                value = marhala, onValueChange = {}, readOnly = true,
                label = { Text("মারহালা (Marhala)") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(mExp) },
                modifier = Modifier.menuAnchor().fillMaxWidth(),
            )
            ExposedDropdownMenu(expanded = mExp, onDismissRequest = { mExp = false }) {
                MARHALAS.keys.forEach { n ->
                    DropdownMenuItem(text = { Text(n) }, onClick = { marhala = n; mExp = false })
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        // Ilhak with history suggestions
        var iExp by remember { mutableStateOf(false) }
        ExposedDropdownMenuBox(expanded = iExp, onExpandedChange = { iExp = it && history.isNotEmpty() }) {
            OutlinedTextField(
                value = ilhak,
                onValueChange = { ilhak = it },
                label = { Text("ইলহাক নম্বর") },
                placeholder = { Text("যেমন g-1/1473") },
                singleLine = true,
                trailingIcon = {
                    if (history.isNotEmpty()) ExposedDropdownMenuDefaults.TrailingIcon(iExp)
                },
                modifier = Modifier.menuAnchor().fillMaxWidth(),
            )
            val matches = history.filter { it.contains(ilhak.trim(), ignoreCase = true) }
            if (matches.isNotEmpty()) {
                ExposedDropdownMenu(expanded = iExp, onDismissRequest = { iExp = false }) {
                    matches.forEach { h ->
                        DropdownMenuItem(text = { Text(h) }, onClick = { ilhak = h; iExp = false })
                    }
                }
            }
        }
        Spacer(Modifier.height(20.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { run() }, enabled = !running, modifier = Modifier.weight(1f)) {
                Text("ফলাফল খুঁজুন")
            }
            if (running) {
                Spacer(Modifier.width(12.dp))
                OutlinedButton(onClick = { cancel = true }) { Text("বাতিল") }
            }
        }
        Spacer(Modifier.height(20.dp))

        if (running) {
            if (progress > 0f) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Text(status, style = MaterialTheme.typography.bodySmall)
        }

        if (result.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Card {
                SelectionContainer {
                    Text(
                        result,
                        modifier = Modifier.padding(14.dp),
                        color = if (ok) Color(0xFF1B5E20) else Color(0xFFB00020),
                        style = TextStyle(fontFamily = FontFamily.Monospace),
                    )
                }
            }
        }
    }
}
