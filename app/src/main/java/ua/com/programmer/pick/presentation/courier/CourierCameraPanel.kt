package ua.com.programmer.pick.presentation.courier

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import ua.com.programmer.pick.core.scanner.CameraScannerManager

/** Camera preview that feeds the app-wide scanner; the owner stops the camera. */
@Composable
fun CourierCameraPanel(
    scanner: CameraScannerManager,
    onPermissionDenied: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasPermission by remember { mutableStateOf(scanner.hasCameraPermission()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
        if (!granted) onPermissionDenied()
    }
    LaunchedEffect(Unit) {
        if (!hasPermission) launcher.launch(Manifest.permission.CAMERA)
    }
    if (hasPermission) {
        val previewView = remember {
            // A TextureView: a SurfaceView ignores the rounded clip.
            PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        }
        LaunchedEffect(previewView) {
            // The label of the previous scan may be read again on purpose.
            scanner.resetDebounce()
            scanner.startCamera(lifecycleOwner, previewView)
        }
        AndroidView(factory = { previewView }, modifier = modifier)
    }
}
