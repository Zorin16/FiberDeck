package app.fiberdeck.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.TabletAndroid
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.ui.graphics.vector.ImageVector
import app.fiberdeck.data.DeviceIcon

fun DeviceIcon.imageVector(): ImageVector = when (this) {
    DeviceIcon.PHONE -> Icons.Rounded.Smartphone
    DeviceIcon.TABLET -> Icons.Rounded.TabletAndroid
    DeviceIcon.LAPTOP -> Icons.Rounded.Laptop
    DeviceIcon.DESKTOP -> Icons.Rounded.DesktopWindows
    DeviceIcon.TV -> Icons.Rounded.Tv
    DeviceIcon.ROUTER -> Icons.Rounded.Router
    DeviceIcon.PRINTER -> Icons.Rounded.Print
    DeviceIcon.WATCH -> Icons.Rounded.Watch
    DeviceIcon.SPEAKER -> Icons.Rounded.Speaker
    DeviceIcon.GAME -> Icons.Rounded.SportsEsports
    DeviceIcon.CAMERA -> Icons.Rounded.PhotoCamera
    DeviceIcon.LIGHT -> Icons.Rounded.Lightbulb
    DeviceIcon.OTHER -> Icons.Rounded.DevicesOther
}

fun DeviceIcon.label(): String = when (this) {
    DeviceIcon.PHONE -> "Phone"
    DeviceIcon.TABLET -> "Tablet"
    DeviceIcon.LAPTOP -> "Laptop"
    DeviceIcon.DESKTOP -> "Desktop"
    DeviceIcon.TV -> "TV"
    DeviceIcon.ROUTER -> "Router"
    DeviceIcon.PRINTER -> "Printer"
    DeviceIcon.WATCH -> "Watch"
    DeviceIcon.SPEAKER -> "Speaker"
    DeviceIcon.GAME -> "Game console"
    DeviceIcon.CAMERA -> "Camera"
    DeviceIcon.LIGHT -> "Light / IoT"
    DeviceIcon.OTHER -> "Other"
}
