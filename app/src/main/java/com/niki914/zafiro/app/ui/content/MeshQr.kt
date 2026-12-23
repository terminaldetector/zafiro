package com.niki914.zafiro.app.ui.content

import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.niki914.uikit.button.ZafiroTonalButton
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.mesh.MeshInvite
import com.niki914.zafiro.app.mesh.MeshScannerActivity
import com.niki914.zafiro.app.ui.model.MeshIntent
import com.niki914.zafiro.app.ui.model.MeshUiState
import com.niki914.zafiro.business.permission.SessionPermissions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun MeshQuickStart(state: MeshUiState, send: (MeshIntent) -> Unit) {
    val context = LocalContext.current
    val scanner = rememberLauncherForActivityResult(ScanContract()) {
        it.contents?.let { code -> send(MeshIntent.Scan(code)) }
    }
    ZafiroTonalButton(stringResource(R.string.mesh_create_hub), {
        if (state.bluetooth && !SessionPermissions.canUseMeshBluetooth(context)) {
            send(MeshIntent.Bluetooth(false, denied = true))
        } else send(MeshIntent.CreateHub)
    }, Modifier.fillMaxWidth(), enabled = state.canCreate)
    ZafiroTonalButton(stringResource(R.string.mesh_scan), {
        scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setCaptureActivity(MeshScannerActivity::class.java).setBeepEnabled(false)
            .setOrientationLocked(false).setBarcodeImageEnabled(false))
    }, Modifier.fillMaxWidth(), enabled = state.name.trim().length in 1..32)
    if (state.invalidQr) Text(stringResource(R.string.mesh_invalid_qr), color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun MeshQrDialog(state: MeshUiState, send: (MeshIntent) -> Unit) {
    val code = state.invite ?: state.scanned ?: return
    val dismiss = { send(MeshIntent.DismissQr) }
    val context = LocalContext.current
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (SessionPermissions.canUseMeshBluetooth(context)) send(MeshIntent.Join)
        else send(MeshIntent.Bluetooth(false, denied = true))
    }
    LaunchedEffect(code) {
        delay((code.expires - System.currentTimeMillis()).coerceAtLeast(0))
        dismiss()
    }
    if (state.invite != null) LifecycleEventEffect(Lifecycle.Event.ON_STOP) { dismiss() }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state.invite != null) {
                    Text(stringResource(R.string.mesh_qr_hint))
                    InviteImage(code)
                    if (code.relay.isNotEmpty()) {
                        ZafiroTonalButton(stringResource(R.string.mesh_copy_room), {
                            send(MeshIntent.CopyInviteRoom)
                        }, Modifier.fillMaxWidth())
                    }
                } else {
                    Text(stringResource(if (code.hub.isEmpty()) R.string.mesh_join_group else R.string.mesh_join_device))
                    if (code.hub.isNotEmpty()) Text(stringResource(R.string.mesh_coordinator, code.hub))
                    if (code.local) Text(stringResource(R.string.mesh_local))
                    if (code.bluetooth) Text(stringResource(R.string.mesh_bluetooth))
                    if (code.relay.isNotEmpty()) Text(code.relay)
                    val unsupported = code.bluetooth && Build.VERSION.SDK_INT < 31
                    if (unsupported || code.bluetooth && state.bluetoothDenied) {
                        Text(stringResource(R.string.mesh_ble_permission), color = MaterialTheme.colorScheme.error)
                    }
                    ZafiroTonalButton(stringResource(R.string.mesh_connect), {
                        if (code.bluetooth && !SessionPermissions.canUseMeshBluetooth(context)) {
                            request.launch(SessionPermissions.meshRequest())
                        } else send(MeshIntent.Join)
                    }, Modifier.fillMaxWidth(), enabled = !unsupported)
                }
                ZafiroTonalButton(stringResource(R.string.mesh_qr_close), dismiss, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun InviteImage(code: MeshInvite) {
    val image by produceState<ImageBitmap?>(null, code) {
        value = withContext(Dispatchers.Default) {
            val size = 768
            val bits = QRCodeWriter().encode(code.encode(), BarcodeFormat.QR_CODE, size, size)
            val pixels = IntArray(size * size) { if (bits[it % size, it / size]) 0xff000000.toInt() else -1 }
            Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
    }
    image?.let { Image(it, null, Modifier.fillMaxWidth().aspectRatio(1f), filterQuality = FilterQuality.None) }
}
