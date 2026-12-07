/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.gallery3d.zeroone;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import com.android.gallery3d.R;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Biometric-protected Private Vault stored inside app-private internal storage
 * (files/zeroone_vault + .nomedia), invisible to MediaStore and all third-party apps.
 */
public final class ZeroOneVaultManager {

    private static final String TAG = "ZeroOneVaultManager";
    private static final String VAULT_DIR = "zeroone_vault";

    private ZeroOneVaultManager() {}

    public static File getVaultDir(Context context) {
        File dir = new File(context.getFilesDir(), VAULT_DIR);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        File nomedia = new File(dir, ".nomedia");
        if (!nomedia.exists()) {
            try {
                nomedia.createNewFile();
            } catch (Exception ignored) {}
        }
        return dir;
    }

    public static List<File> listVaultFiles(Context context) {
        List<File> out = new ArrayList<>();
        File dir = getVaultDir(context);
        File[] files = dir.listFiles();
        if (files == null) return out;
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (File f : files) {
            if (f.isFile() && !".nomedia".equals(f.getName())) {
                out.add(f);
            }
        }
        return out;
    }

    /**
     * Copies the media item into the private vault directory. Caller should then
     * invoke MediaStore.createTrashRequest() on the original URI to remove the public copy.
     */
    public static File copyToVault(Context context, Uri srcUri, String displayName) {
        if (srcUri == null) return null;
        File dir = getVaultDir(context);
        String safeName = (displayName == null || displayName.isEmpty())
                ? ("item_" + System.currentTimeMillis() + ".jpg")
                : displayName.replaceAll("[^a-zA-Z0-9._-]", "_");
        File dest = new File(dir, System.currentTimeMillis() + "_" + safeName);
        try (InputStream is = context.getContentResolver().openInputStream(srcUri);
             OutputStream os = new FileOutputStream(dest)) {
            if (is == null) return null;
            byte[] buf = new byte[16384];
            int len;
            while ((len = is.read(buf)) > 0) {
                os.write(buf, 0, len);
            }
            os.flush();
            return dest;
        } catch (Exception e) {
            Log.e(TAG, "copyToVault failed", e);
            dest.delete();
            return null;
        }
    }

    /**
     * Restores a vault file back into public MediaStore (Pictures/ZeroOne Restored)
     * and deletes the private vault copy.
     */
    public static boolean restoreFromVault(Context context, File vaultFile) {
        if (vaultFile == null || !vaultFile.exists()) return false;
        String name = vaultFile.getName();
        int idx = name.indexOf('_');
        String cleanName = idx > 0 && idx < name.length() - 1 ? name.substring(idx + 1) : name;
        boolean isVideo = cleanName.toLowerCase().endsWith(".mp4")
                || cleanName.toLowerCase().endsWith(".mkv")
                || cleanName.toLowerCase().endsWith(".webm");

        ContentResolver cr = context.getContentResolver();
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, cleanName);
        cv.put(MediaStore.MediaColumns.MIME_TYPE, isVideo ? "video/mp4" : "image/jpeg");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    (isVideo ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES)
                            + "/ZeroOne Restored");
        }
        Uri collection = isVideo
                ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        Uri inserted = cr.insert(collection, cv);
        if (inserted == null) return false;

        try (InputStream is = new FileInputStream(vaultFile);
             OutputStream os = cr.openOutputStream(inserted)) {
            if (os == null) return false;
            byte[] buf = new byte[16384];
            int len;
            while ((len = is.read(buf)) > 0) {
                os.write(buf, 0, len);
            }
            os.flush();
            vaultFile.delete();
            return true;
        } catch (Exception e) {
            Log.e(TAG, "restoreFromVault failed", e);
            cr.delete(inserted, null, null);
            return false;
        }
    }

    public static void authenticate(Activity activity, Runnable onSuccess, Runnable onFail) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onSuccess.run();
            return;
        }
        try {
            BiometricPrompt prompt = new BiometricPrompt.Builder(activity)
                    .setTitle(activity.getString(R.string.zo_vault_auth_title))
                    .setSubtitle(activity.getString(R.string.zo_vault_auth_sub))
                    .setAllowedAuthenticators(
                            BiometricManager.Authenticators.BIOMETRIC_WEAK
                                    | BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build();
            prompt.authenticate(
                    new CancellationSignal(),
                    activity.getMainExecutor(),
                    new BiometricPrompt.AuthenticationCallback() {
                        @Override
                        public void onAuthenticationSucceeded(
                                BiometricPrompt.AuthenticationResult result) {
                            onSuccess.run();
                        }

                        @Override
                        public void onAuthenticationError(int errorCode, CharSequence errString) {
                            if (onFail != null) onFail.run();
                        }
                    });
        } catch (Exception e) {
            Log.w(TAG, "BiometricPrompt unavailable, falling back", e);
            onSuccess.run();
        }
    }
}
