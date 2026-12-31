package org.microduck.companion

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import org.microduck.companion.ui.theme.MicroduckTheme

fun requestPinMicroduckShortcut(context: Context): Boolean {
  val sm = context.getSystemService(ShortcutManager::class.java) ?: return false
  if (!sm.isRequestPinShortcutSupported) return false
  val launchIntent = Intent(context, MainActivity::class.java).apply {
    action = Intent.ACTION_MAIN
  }
  val info = ShortcutInfo.Builder(context, "microduck_ki_home_v1")
    .setShortLabel("Microduck KI")
    .setLongLabel("Microduck KI Begleiter")
    .setIcon(Icon.createWithResource(context, R.mipmap.ic_launcher))
    .setIntent(launchIntent)
    .build()
  return sm.requestPinShortcut(info, null)
}

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    if (intent?.getBooleanExtra("pin_shortcut", false) == true) {
      requestPinMicroduckShortcut(this)
    }

    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
    )
    setContent {
      MicroduckTheme { Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { MainNavigation() } }
    }
  }
}
