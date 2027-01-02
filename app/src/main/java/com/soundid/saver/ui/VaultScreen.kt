package com.soundid.saver.ui

import android.app.Activity
import android.graphics.Bitmap
import android.util.LruCache
import android.view.WindowManager
import android.widget.Toast
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.soundid.saver.data.MediaKind
import com.soundid.saver.data.UserSettings
import com.soundid.saver.data.VaultEntry
import com.soundid.saver.data.VaultStorageMode
import com.soundid.saver.data.formatBytes
import com.soundid.saver.data.formatDuration
import com.soundid.saver.engine.MediaValidator
import com.soundid.saver.engine.VaultManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Private Vault Screen (Prism v3.7.1).
 *
 * - Passcode-first unlock: biometric prompt ONLY auto-launches when the user explicitly
 *   enables it AND the device has a fingerprint/face enrolled.
 * - Sleek Vault Settings sub-view (NO timeout option):
 *   - Change passcode (requires current passcode + new passcode, eye visibility toggles)
 *   - Enable biometric authentication toggle (off by default)
 *   - Vault storage mode toggle (Vault only vs Hide on device)
 *   - Disable Vault (restores all hidden items back to Downloads/SoundID first)
 * - Sets FLAG_SECURE while open so screenshots & Recents previews stay blank.
 */
@Composable
fun VaultScreen(
    entries: List<VaultEntry>,
    settings: UserSettings,
    unlocked: Boolean,
    thumbCache: LruCache<String, Bitmap>,
    onUnlocked: () -> Unit,
    onSavePin: (hash: String, biometricEnabled: Boolean) -> Unit,
    onToggleBiometric: (Boolean) -> Unit,
    onChangeStorageMode: (VaultStorageMode) -> Unit,
    onDisableVault: () -> Unit,
    onPlayVaultEntry: (VaultEntry) -> Unit,
    onRestoreEntry: (VaultEntry) -> Unit,
    onDeleteEntry: (VaultEntry) -> Unit,
    onLockAndBack: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? FragmentActivity
    val p = LocalAppPalette.current

    val biometricAvailable = remember(context) {
        val mgr = BiometricManager.from(context)
        val res = mgr.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK)
        res == BiometricManager.BIOMETRIC_SUCCESS
    }

    var pinInput by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var showPin by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    var authError by remember { mutableStateOf<String?>(null) }
    var enableBioSetup by remember { mutableStateOf(false) }
    var showVaultSettings by remember { mutableStateOf(false) }
    var showChangePinDialog by remember { mutableStateOf(false) }
    var showDisableConfirm by remember { mutableStateOf(false) }

    // Block screenshots & Recents previews while Private Vault is visible
    DisposableEffect(activity) {
        val win = (activity as? Activity)?.window
        win?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            win?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    fun launchBiometricPrompt() {
        val fa = activity ?: return
        val executor = ContextCompat.getMainExecutor(fa)
        val prompt = BiometricPrompt(
            fa,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    authError = null
                    onUnlocked()
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                        errorCode != BiometricPrompt.ERROR_USER_CANCELED
                    ) {
                        authError = errString.toString()
                    }
                }
                override fun onAuthenticationFailed() {
                    authError = "Fingerprint not recognized — use passcode or try again"
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock Private Vault")
            .setSubtitle("Use fingerprint or face to view hidden files")
            .setNegativeButtonText("Use passcode")
            .build()
        prompt.authenticate(info)
    }

    val needsSetup = settings.vaultPinHash.isBlank()

    // ONLY auto-launch fingerprint prompt if the user explicitly enabled it AND biometric hardware is enrolled
    LaunchedEffect(needsSetup, unlocked, settings.vaultBiometricEnabled, biometricAvailable) {
        if (!needsSetup && !unlocked && settings.vaultBiometricEnabled && biometricAvailable) {
            launchBiometricPrompt()
        }
    }

    AquaticBackground {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            if (showVaultSettings) showVaultSettings = false
                            else onLockAndBack()
                        },
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color(0x22FFFFFF))
                    ) {
                        Icon(Icons.Outlined.ArrowBack, contentDescription = "Back", tint = AppColors.TextPrimary)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (showVaultSettings) "Vault" else "Private Vault",
                            color = AppColors.TextPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (!showVaultSettings) {
                            Text(
                                when {
                                    needsSetup -> "Set passcode to hide videos & audio"
                                    !unlocked -> "Locked · Hidden from Gallery"
                                    else -> "${entries.size} item${if (entries.size == 1) "" else "s"} · ${if (settings.vaultStorageMode == VaultStorageMode.HIDE_ON_DEVICE) "Hide on device" else "Vault only"}"
                                },
                                color = AppColors.TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                    if (!needsSetup && unlocked && !showVaultSettings) {
                        IconButton(
                            onClick = { showVaultSettings = true },
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color(0x18FFFFFF))
                        ) {
                            Icon(Icons.Outlined.Settings, contentDescription = "Vault settings", tint = p.accent, modifier = Modifier.size(20.dp))
                        }
                    }
                }

                when {
                    // 1. First-time Vault Passcode setup (biometric OFF by default!)
                    needsSetup -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            GlassBentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(20.dp)) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(62.dp)
                                            .clip(RoundedCornerShape(20.dp))
                                            .background(p.accent.copy(alpha = 0.16f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Outlined.Lock, null, tint = p.accent, modifier = Modifier.size(30.dp))
                                    }
                                    Spacer(Modifier.height(12.dp))
                                    Text("Create Vault Passcode", color = AppColors.TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        "Passcode can't be recovered if lost. Keep it somewhere safe.",
                                        color = AppColors.TextSecondary,
                                        fontSize = 12.sp,
                                        lineHeight = 17.sp
                                    )
                                    Spacer(Modifier.height(16.dp))
                                    OutlinedTextField(
                                        value = pinInput,
                                        onValueChange = { pinInput = it; authError = null },
                                        modifier = Modifier.fillMaxWidth(),
                                        label = { Text("Passcode or password (min 4 chars)", fontSize = 13.sp) },
                                        singleLine = true,
                                        visualTransformation = if (showPin) VisualTransformation.None else PasswordVisualTransformation(),
                                        trailingIcon = {
                                            IconButton(onClick = { showPin = !showPin }) {
                                                Icon(
                                                    if (showPin) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                                    contentDescription = "Show/hide",
                                                    tint = AppColors.TextSecondary
                                                )
                                            }
                                        },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                        shape = RoundedCornerShape(14.dp),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = p.accent,
                                            unfocusedBorderColor = Color(0x33FFFFFF),
                                            focusedTextColor = AppColors.TextPrimary,
                                            unfocusedTextColor = AppColors.TextPrimary
                                        )
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = confirmPin,
                                        onValueChange = { confirmPin = it; authError = null },
                                        modifier = Modifier.fillMaxWidth(),
                                        label = { Text("Confirm passcode", fontSize = 13.sp) },
                                        singleLine = true,
                                        visualTransformation = if (showConfirm) VisualTransformation.None else PasswordVisualTransformation(),
                                        trailingIcon = {
                                            IconButton(onClick = { showConfirm = !showConfirm }) {
                                                Icon(
                                                    if (showConfirm) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                                    contentDescription = "Show/hide",
                                                    tint = AppColors.TextSecondary
                                                )
                                            }
                                        },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                        shape = RoundedCornerShape(14.dp),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = p.accent,
                                            unfocusedBorderColor = Color(0x33FFFFFF),
                                            focusedTextColor = AppColors.TextPrimary,
                                            unfocusedTextColor = AppColors.TextPrimary
                                        )
                                    )
                                    Spacer(Modifier.height(12.dp))
                                    VaultStorageModePicker(
                                        selected = settings.vaultStorageMode,
                                        onSelect = onChangeStorageMode
                                    )
                                    if (biometricAvailable) {
                                        Spacer(Modifier.height(12.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text("Enable biometric unlock", color = AppColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                                Text("Off by default — unlock with Fingerprint/Face", color = AppColors.TextMuted, fontSize = 11.sp)
                                            }
                                            Switch(checked = enableBioSetup, onCheckedChange = { enableBioSetup = it })
                                        }
                                    }
                                    if (authError != null) {
                                        Spacer(Modifier.height(8.dp))
                                        Text(authError!!, color = AppColors.DangerCoral, fontSize = 12.sp)
                                    }
                                    Spacer(Modifier.height(16.dp))
                                    AquaPillButton(
                                        onClick = {
                                            when {
                                                pinInput.length < 4 -> authError = "Use at least 4 characters"
                                                pinInput != confirmPin -> authError = "Passcodes do not match"
                                                else -> {
                                                    val hashed = VaultManager.hashPin(pinInput)
                                                    onSavePin(hashed, enableBioSetup && biometricAvailable)
                                                    pinInput = ""
                                                    confirmPin = ""
                                                    onUnlocked()
                                                    Toast.makeText(context, "Private Vault ready", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Outlined.LockOpen, null, tint = p.onAccent, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text("Enable Private Vault", color = p.onAccent, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            Spacer(Modifier.height(24.dp))
                        }
                    }

                    // 2. Locked Vault — always shows passcode screen cleanly (fingerprint only if enabled!)
                    !unlocked -> {
                        Spacer(Modifier.height(24.dp))
                        GlassBentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(22.dp)) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(66.dp)
                                        .clip(CircleShape)
                                        .background(p.accent.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Outlined.Lock, null, tint = p.accent, modifier = Modifier.size(32.dp))
                                }
                                Spacer(Modifier.height(14.dp))
                                Text("Enter Vault Passcode", color = AppColors.TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(14.dp))
                                OutlinedTextField(
                                    value = pinInput,
                                    onValueChange = { pinInput = it; authError = null },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("Passcode or password", fontSize = 13.sp) },
                                    singleLine = true,
                                    visualTransformation = if (showPin) VisualTransformation.None else PasswordVisualTransformation(),
                                    trailingIcon = {
                                        IconButton(onClick = { showPin = !showPin }) {
                                            Icon(
                                                if (showPin) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                                contentDescription = "Show/hide",
                                                tint = AppColors.TextSecondary
                                            )
                                        }
                                    },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = p.accent,
                                        unfocusedBorderColor = Color(0x33FFFFFF),
                                        focusedTextColor = AppColors.TextPrimary,
                                        unfocusedTextColor = AppColors.TextPrimary
                                    )
                                )
                                if (authError != null) {
                                    Spacer(Modifier.height(8.dp))
                                    Text(authError!!, color = AppColors.DangerCoral, fontSize = 12.sp)
                                }
                                Spacer(Modifier.height(16.dp))
                                AquaPillButton(
                                    onClick = {
                                        if (VaultManager.verifyPin(pinInput, settings.vaultPinHash)) {
                                            pinInput = ""
                                            authError = null
                                            onUnlocked()
                                        } else {
                                            authError = "Wrong passcode"
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Unlock", color = p.onAccent, fontWeight = FontWeight.Bold)
                                }
                                if (settings.vaultBiometricEnabled && biometricAvailable) {
                                    Spacer(Modifier.height(10.dp))
                                    OutlinedButton(
                                        onClick = { launchBiometricPrompt() },
                                        modifier = Modifier.fillMaxWidth().height(46.dp),
                                        shape = CircleShape,
                                        border = androidx.compose.foundation.BorderStroke(1.dp, p.borderTop),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = p.accent)
                                    ) {
                                        Icon(Icons.Outlined.Fingerprint, null, modifier = Modifier.size(19.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text("Use Fingerprint / Face", fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }

                    // 3. Vault Settings Sub-view (Noto-inspired clean card, NO timeout option!)
                    showVaultSettings -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            GlassBentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
                                // Change passcode
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { showChangePinDialog = true }
                                        .padding(vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Outlined.Key, null, tint = AppColors.TextPrimary, modifier = Modifier.size(21.dp))
                                    Spacer(Modifier.width(14.dp))
                                    Text("Change passcode", color = AppColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                }

                                HorizontalDivider(color = AppColors.Divider, modifier = Modifier.padding(vertical = 6.dp))

                                // Enable biometric authentication (Fingerprint / Face)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Outlined.Fingerprint, null, tint = AppColors.TextPrimary, modifier = Modifier.size(21.dp))
                                    Spacer(Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "Enable biometric authentication",
                                            color = AppColors.TextPrimary,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            if (biometricAvailable) {
                                                "Allow unlocking the vault with Fingerprint or Face."
                                            } else {
                                                "No fingerprint or face enrolled on this device — passcode only."
                                            },
                                            color = AppColors.TextSecondary,
                                            fontSize = 12.sp,
                                            lineHeight = 16.sp
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Switch(
                                        checked = settings.vaultBiometricEnabled && biometricAvailable,
                                        enabled = biometricAvailable,
                                        onCheckedChange = { onToggleBiometric(it) }
                                    )
                                }

                                HorizontalDivider(color = AppColors.Divider, modifier = Modifier.padding(vertical = 10.dp))

                                // Vault storage mode toggle
                                Text(
                                    "Storage mode for moved files",
                                    color = AppColors.TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(Modifier.height(8.dp))
                                VaultStorageModePicker(
                                    selected = settings.vaultStorageMode,
                                    onSelect = onChangeStorageMode
                                )
                            }

                            // Disable Vault (amber action card — restores all files cleanly first!)
                            GlassBentoCard(
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(16.dp),
                                onClick = { showDisableConfirm = true }
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Outlined.RemoveModerator, null, tint = AppColors.WarnAmber, modifier = Modifier.size(21.dp))
                                    Spacer(Modifier.width(14.dp))
                                    Column {
                                        Text("Disable", color = AppColors.WarnAmber, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "Restores hidden files to Downloads & clears passcode",
                                            color = AppColors.TextMuted,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(24.dp))
                        }
                    }

                    // 4. Unlocked Vault Library
                    else -> {
                        if (entries.isEmpty()) {
                            GlassBentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(20.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Icon(Icons.Outlined.Lock, null, tint = p.accent, modifier = Modifier.size(24.dp))
                                    Text(
                                        "Your Vault is empty. Tap the 3-dot menu on any video or MP3 in Downloads and pick \"Move to Vault\" to hide it from Gallery.",
                                        color = AppColors.TextSecondary,
                                        fontSize = 12.sp,
                                        lineHeight = 17.sp
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = 28.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(entries, key = { it.id }) { entry ->
                                    VaultEntryCard(
                                        entry = entry,
                                        thumbCache = thumbCache,
                                        onPlay = { onPlayVaultEntry(entry) },
                                        onRestore = { onRestoreEntry(entry) },
                                        onDelete = { onDeleteEntry(entry) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Change Passcode Modal (requires CURRENT passcode + NEW passcode with eye toggles)
    if (showChangePinDialog) {
        var currentPin by remember { mutableStateOf("") }
        var newPin by remember { mutableStateOf("") }
        var showCur by remember { mutableStateOf(false) }
        var showNew by remember { mutableStateOf(false) }
        var dlgErr by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showChangePinDialog = false },
            containerColor = p.dialogBg,
            title = { Text("Change passcode", color = AppColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0x18FFFFFF))
                            .padding(12.dp)
                    ) {
                        Text(
                            "Vault passcode can't be recovered if you lose it, make sure to store it somewhere safe.",
                            color = AppColors.TextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                    Text("Current vault passcode", color = AppColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    OutlinedTextField(
                        value = currentPin,
                        onValueChange = { currentPin = it; dlgErr = null },
                        placeholder = { Text("Current passcode", fontSize = 13.sp) },
                        singleLine = true,
                        visualTransformation = if (showCur) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showCur = !showCur }) {
                                Icon(
                                    if (showCur) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = "Show/hide",
                                    tint = AppColors.TextSecondary
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        shape = RoundedCornerShape(12.dp)
                    )
                    Text("New vault passcode", color = AppColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    OutlinedTextField(
                        value = newPin,
                        onValueChange = { newPin = it; dlgErr = null },
                        placeholder = { Text("New passcode (min 4 chars)", fontSize = 13.sp) },
                        singleLine = true,
                        visualTransformation = if (showNew) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showNew = !showNew }) {
                                Icon(
                                    if (showNew) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = "Show/hide",
                                    tint = AppColors.TextSecondary
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        shape = RoundedCornerShape(12.dp)
                    )
                    if (dlgErr != null) {
                        Text(dlgErr!!, color = AppColors.DangerCoral, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        when {
                            !VaultManager.verifyPin(currentPin, settings.vaultPinHash) ->
                                dlgErr = "Current passcode is incorrect"
                            newPin.length < 4 ->
                                dlgErr = "New passcode must be at least 4 characters"
                            else -> {
                                onSavePin(VaultManager.hashPin(newPin), settings.vaultBiometricEnabled)
                                showChangePinDialog = false
                                Toast.makeText(context, "Passcode updated", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.onAccent)
                ) { Text("Update passcode", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showChangePinDialog = false }) { Text("Cancel", color = AppColors.TextSecondary) }
            }
        )
    }

    if (showDisableConfirm) {
        AlertDialog(
            onDismissRequest = { showDisableConfirm = false },
            containerColor = p.dialogBg,
            title = { Text("Disable Private Vault?", color = AppColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    if (entries.isEmpty()) "This clears your Vault passcode."
                    else "All ${entries.size} hidden file(s) will be restored back to Downloads/SoundID and reappear in Gallery before disabling the Vault.",
                    color = AppColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDisableConfirm = false
                        showVaultSettings = false
                        onDisableVault()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.WarnAmber, contentColor = Color.Black)
                ) { Text("Disable Vault", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showDisableConfirm = false }) { Text("Cancel", color = AppColors.TextSecondary) }
            }
        )
    }
}

@Composable
fun VaultStorageModePicker(
    selected: VaultStorageMode,
    onSelect: (VaultStorageMode) -> Unit
) {
    val p = LocalAppPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StorageModeRow(
            title = "Vault only (delete original)",
            subtitle = "Deletes file from Downloads/Gallery and keeps it only inside Prism Vault.",
            icon = Icons.Outlined.DeleteForever,
            active = selected == VaultStorageMode.VAULT_ONLY,
            accent = p.accent,
            onClick = { onSelect(VaultStorageMode.VAULT_ONLY) }
        )
        StorageModeRow(
            title = "Hide on device",
            subtitle = "Hides file in Downloads/SoundID/.vault (invisible to Gallery); comes right back when removed from Vault.",
            icon = Icons.Outlined.VisibilityOff,
            active = selected == VaultStorageMode.HIDE_ON_DEVICE,
            accent = p.accent,
            onClick = { onSelect(VaultStorageMode.HIDE_ON_DEVICE) }
        )
    }
}

@Composable
private fun StorageModeRow(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (active) accent.copy(alpha = 0.14f) else Color(0x14FFFFFF))
            .border(
                width = 1.dp,
                color = if (active) accent.copy(alpha = 0.70f) else Color(0x22FFFFFF),
                shape = RoundedCornerShape(14.dp)
            )
            .clickable { onClick() }
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = if (active) accent else AppColors.TextSecondary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = AppColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = AppColors.TextSecondary, fontSize = 11.sp, lineHeight = 15.sp)
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            if (active) Icons.Outlined.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (active) accent else AppColors.TextMuted,
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun VaultEntryCard(
    entry: VaultEntry,
    thumbCache: LruCache<String, Bitmap>,
    onPlay: () -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit
) {
    val p = LocalAppPalette.current
    var menuExpanded by remember { mutableStateOf(false) }
    val cacheKey = "vault:${entry.id}"
    var thumb by remember(cacheKey) { mutableStateOf(thumbCache.get(cacheKey)) }

    LaunchedEffect(cacheKey) {
        if (thumb == null && entry.kind == MediaKind.VIDEO) {
            val loaded = withContext(Dispatchers.IO) { MediaValidator.extractThumbnail(File(entry.vaultPath)) }
            if (loaded != null) {
                thumbCache.put(cacheKey, loaded)
                thumb = loaded
            }
        }
    }

    GlassBentoCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onPlay() },
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(width = 72.dp, height = 50.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(p.accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                val bmp = thumb
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = entry.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Color(0x99000000)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Outlined.PlayArrow, null, tint = Color.White, modifier = Modifier.size(15.dp))
                    }
                } else {
                    Icon(
                        if (entry.kind == MediaKind.AUDIO) Icons.Outlined.MusicNote else Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        tint = p.accent,
                        modifier = Modifier.size(22.dp)
                    )
                }
                if (entry.durationMs > 0L) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(3.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color(0xBB000000))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    ) {
                        Text(formatDuration(entry.durationMs / 1000L), color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    entry.displayName,
                    color = AppColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                val modeTag = if (entry.storageMode == VaultStorageMode.HIDE_ON_DEVICE) "Hidden" else "Vault only"
                val meta = buildList {
                    add(entry.ext.uppercase())
                    if (entry.width > 0 && entry.height > 0) add("${entry.width}×${entry.height}")
                    add(formatBytes(entry.sizeBytes))
                    add(modeTag)
                }.joinToString(" · ")
                Text(meta, color = AppColors.TextSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            Box {
                IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = "Options", tint = AppColors.TextSecondary, modifier = Modifier.size(19.dp))
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    modifier = Modifier.background(p.dialogBg)
                ) {
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Outlined.LockOpen, null, tint = p.accent, modifier = Modifier.size(18.dp)) },
                        text = { Text("Take out of Vault", color = AppColors.TextPrimary, fontSize = 13.sp) },
                        onClick = {
                            menuExpanded = false
                            onRestore()
                        }
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = AppColors.DangerCoral, modifier = Modifier.size(18.dp)) },
                        text = { Text("Delete", color = AppColors.DangerCoral, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        }
                    )
                }
            }
        }
    }
}
