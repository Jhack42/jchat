package com.example.jchat.features.update

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.jchat.BuildConfig
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.data.update.ApkDownloader
import com.example.jchat.data.update.ApkInstallResult
import com.example.jchat.data.update.ApkInstaller
import com.example.jchat.data.update.GithubRelease
import com.example.jchat.data.update.GithubReleaseService
import com.example.jchat.data.update.UpdateCheckResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun UpdateCenterScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val releaseService = remember { GithubReleaseService() }
    val downloader = remember { ApkDownloader() }
    val installer = remember { ApkInstaller() }
    var checkResult by remember { mutableStateOf<UpdateCheckResult?>(null) }
    var checking by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    suspend fun checkForUpdate() {
        checking = true
        message = null
        try {
            checkResult = releaseService.checkForUpdate(BuildConfig.VERSION_NAME)
            downloadedApk = null
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            message = exception.message ?: "No se pudo consultar GitHub."
            checkResult = null
        } finally {
            checking = false
        }
    }

    fun launchInstaller(apk: File) {
        try {
            when (installer.install(context, apk)) {
                ApkInstallResult.Launched -> message =
                    "Android abrirá el instalador. Confirma la actualización para conservar tus datos."
                ApkInstallResult.PermissionRequired -> message =
                    "Permite a JChat instalar aplicaciones y vuelve aquí para continuar."
            }
        } catch (exception: ActivityNotFoundException) {
            message = "No se encontró el instalador de paquetes de Android."
        } catch (exception: SecurityException) {
            message = "Android no permitió abrir el instalador."
        } catch (exception: IllegalArgumentException) {
            message = exception.message ?: "No se pudo preparar el APK para instalar."
        }
    }

    LaunchedEffect(Unit) {
        checkForUpdate()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, top = 8.dp, end = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            androidx.compose.material3.IconButton(onClick = onBack) {
                MaterialSymbol("arrow_back", color = MaterialTheme.colorScheme.primary)
            }
            Text("Actualizaciones", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }

        Text(
            "Versión instalada: ${BuildConfig.VERSION_NAME}",
            Modifier.padding(horizontal = 22.dp),
            style = MaterialTheme.typography.bodyMedium
        )
        Text(
            "Fuente: ${BuildConfig.JCHAT_GITHUB_OWNER}/${BuildConfig.JCHAT_GITHUB_REPOSITORY}",
            Modifier.padding(horizontal = 22.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        when {
            checking -> Row(
                Modifier.fillMaxWidth().padding(horizontal = 22.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator()
                Text("Buscando actualizaciones en GitHub…")
            }
            checkResult?.updateAvailable == true -> {
                val release = checkResult!!.release
                UpdateAvailableCard(
                    release = release,
                    downloadedApk = downloadedApk,
                    downloading = downloading,
                    progress = downloadProgress,
                    onDownloadOrInstall = {
                        val existingApk = downloadedApk
                        if (existingApk != null) {
                            launchInstaller(existingApk)
                        } else {
                            scope.launch {
                                downloading = true
                                downloadProgress = 0f
                                message = null
                                try {
                                    val apk = downloader.download(context, release) {
                                        downloadProgress = it
                                    }
                                    downloadedApk = apk
                                    message = "APK verificado correctamente."
                                    launchInstaller(apk)
                                } catch (exception: CancellationException) {
                                    throw exception
                                } catch (exception: Exception) {
                                    message = exception.message
                                        ?: "No se pudo descargar o verificar la actualización."
                                } finally {
                                    downloading = false
                                }
                            }
                        }
                    },
                    onOpenRelease = {
                        try {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(release.releaseUrl))
                            )
                        } catch (_: ActivityNotFoundException) {
                            message = "No se encontró un navegador para abrir el release."
                        }
                    }
                )
            }
            checkResult != null -> {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("JChat está actualizado", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "La versión más reciente publicada es ${checkResult!!.release.tagName}.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }

        message?.let {
            Text(
                it,
                Modifier.fillMaxWidth().padding(horizontal = 22.dp),
                color = if (it.contains("No se pudo") || it.contains("falló") ||
                    it.contains("no permitió") || it.contains("no se encontró")
                ) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                style = MaterialTheme.typography.bodySmall
            )
        }

        OutlinedButton(
            onClick = { scope.launch { checkForUpdate() } },
            enabled = !checking && !downloading,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp)
        ) {
            Text("Buscar actualizaciones")
        }
    }
}

@Composable
private fun UpdateAvailableCard(
    release: GithubRelease,
    downloadedApk: File?,
    downloading: Boolean,
    progress: Float,
    onDownloadOrInstall: () -> Unit,
    onOpenRelease: () -> Unit
) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Hay una actualización disponible", style = MaterialTheme.typography.titleMedium)
            Text(
                "${release.name} (${release.tagName})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                if (release.notes.isBlank()) "Este release no incluye notas." else release.notes,
                style = MaterialTheme.typography.bodyMedium
            )
            if (release.sha256 == null) {
                Text(
                    "No se puede instalar todavía: GitHub no proporciona el SHA-256 de este APK.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (downloading) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    if (progress > 0f) "Descargando: ${(progress * 100).toInt()}%" else "Iniciando descarga…",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onDownloadOrInstall,
                    enabled = !downloading &&
                        (downloadedApk != null || release.sha256 != null)
                ) {
                    Text(
                        when {
                            downloading -> "Descargando…"
                            downloadedApk != null -> "Instalar actualización"
                            else -> "Descargar e instalar"
                        }
                    )
                }
                OutlinedButton(onClick = onOpenRelease) {
                    Text("Ver release")
                }
            }
        }
    }
}
