package com.mscport.mscapp; // আপনার প্রজেক্টের আসল package নাম দিন

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.ContactsContract;
import android.util.Base64;
import android.view.View;
import android.view.WindowManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

public class MainActivity extends AppCompatActivity {

    private static final int REQ_RUNTIME_PERMISSIONS = 201;

    private WebView webView;
    private long lastDownloadId = -1;
    private boolean isReceiverRegistered = false;

    private ValueCallback<Uri[]> filePathCallback;
    private PermissionRequest pendingPermissionRequest;

    private final ActivityResultLauncher<String[]> fileChooserLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
                if (filePathCallback != null) {
                    Uri[] result = (uris != null && !uris.isEmpty())
                            ? uris.toArray(new Uri[0])
                            : null;
                    filePathCallback.onReceiveValue(result);
                    filePathCallback = null;
                }
            });

    private final ActivityResultLauncher<Void> contactPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.PickContact(), contactUri -> {
                if (contactUri == null || webView == null) {
                    return;
                }
                sendSelectedContactToJs(contactUri);
            });

    private final BroadcastReceiver onDownloadComplete = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) {
                return;
            }
            long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
            if (id == -1 || id != lastDownloadId) {
                return;
            }
            DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            if (dm == null) {
                return;
            }
            Uri fileUri = dm.getUriForDownloadedFile(id);
            String mimeType = dm.getMimeTypeForDownloadedFile(id);
            if (fileUri != null) {
                openFileWithIntent(fileUri, mimeType);
            }
        }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        webView = new WebView(this);
        setContentView(webView);

        requestNeededPermissions();
        registerDownloadReceiver();
        configureWebView(webView);

        // আপনার লোকাল বা অনলাইন HTML URL সেট করুন
        // যেমন: webView.loadUrl("file:///android_asset/index.html");
        webView.loadUrl("file:///android_asset/index.html");
    }

    private void requestNeededPermissions() {
        String[] perms = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                ? new String[]{
                        Manifest.permission.CAMERA,
                        Manifest.permission.READ_CONTACTS,
                        Manifest.permission.POST_NOTIFICATIONS
                }
                : new String[]{
                        Manifest.permission.CAMERA,
                        Manifest.permission.READ_CONTACTS
                };

        boolean needAsk = false;
        for (String p : perms) {
            if (ContextCompat.checkSelfPermission(this, p) != PackageManager.PERMISSION_GRANTED) {
                needAsk = true;
                break;
            }
        }
        if (needAsk) {
            ActivityCompat.requestPermissions(this, perms, REQ_RUNTIME_PERMISSIONS);
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView(WebView wv) {
        WebSettings settings = wv.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }

        wv.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");
        wv.setWebViewClient(new WebViewClient());

        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.CAMERA)
                            == PackageManager.PERMISSION_GRANTED) {
                        runOnUiThread(() -> request.grant(request.getResources()));
                    } else {
                        pendingPermissionRequest = request;
                        ActivityCompat.requestPermissions(
                                MainActivity.this,
                                new String[]{Manifest.permission.CAMERA},
                                REQ_RUNTIME_PERMISSIONS
                        );
                    }
                }
            }

            @Override
            public boolean onShowFileChooser(WebView view,
                                           ValueCallback<Uri[]> callback,
                                           FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                try {
                    fileChooserLauncher.launch(new String[]{"*/*"});
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
                return true;
            }
        });

        wv.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent,
                                        String contentDisposition, String mimetype, long contentLength) {
                if (url == null) {
                    return;
                }
                if (url.startsWith("blob:") || url.startsWith("data:")) {
                    Toast.makeText(
                            MainActivity.this,
                            "ফাইল তৈরি হচ্ছে—অ্যাপের ভেতর থেকে ওপেন করুন",
                            Toast.LENGTH_SHORT
                    ).show();
                    return;
                }

                String fileName = URLUtil.guessFileName(url, contentDisposition, mimetype);
                DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
                if (mimetype != null && !mimetype.isEmpty()) {
                    request.setMimeType(mimetype);
                }
                if (userAgent != null && !userAgent.isEmpty()) {
                    request.addRequestHeader("User-Agent", userAgent);
                }
                request.setTitle(fileName);
                request.setDescription("ডাউনলোড হচ্ছে...");
                request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);

                DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                if (dm != null) {
                    lastDownloadId = dm.enqueue(request);
                    Toast.makeText(MainActivity.this, fileName + " ডাউনলোড শুরু হয়েছে", Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    private void sendSelectedContactToJs(Uri contactUri) {
        String name = "";
        String phone = "";

        try (Cursor cursor = getContentResolver().query(contactUri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idIdx = cursor.getColumnIndex(ContactsContract.Contacts._ID);
                int nameIdx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME);
                int hasPhoneIdx = cursor.getColumnIndex(ContactsContract.Contacts.HAS_PHONE_NUMBER);

                String contactId = (idIdx != -1) ? cursor.getString(idIdx) : null;
                name = (nameIdx != -1) ? cursor.getString(nameIdx) : "";
                int hasPhone = (hasPhoneIdx != -1) ? cursor.getInt(hasPhoneIdx) : 0;

                if (hasPhone > 0 && contactId != null) {
                    try (Cursor phoneCursor = getContentResolver().query(
                            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                            null,
                            ContactsContract.CommonDataKinds.Phone.CONTACT_ID + " = ?",
                            new String[]{contactId},
                            null
                    )) {
                        if (phoneCursor != null && phoneCursor.moveToFirst()) {
                            int numIdx = phoneCursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER);
                            if (numIdx != -1) {
                                phone = phoneCursor.getString(numIdx);
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            Toast.makeText(this, "Contact পড়তে সমস্যা হয়েছে", Toast.LENGTH_SHORT).show();
        }

        try {
            JSONObject json = new JSONObject();
            json.put("name", name != null ? name : "");
            json.put("phone", phone != null ? phone : "");
            String payload = JSONObject.quote(json.toString());

            webView.post(() -> webView.evaluateJavascript(
                    "if (typeof window.onAndroidContactPicked === 'function') { window.onAndroidContactPicked(" + payload + "); }",
                    null
            ));
        } catch (Exception ignored) {
        }
    }

    private void openFileWithIntent(Uri uri, String mimeType) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, (mimeType != null && !mimeType.isEmpty()) ? mimeType : "*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(Intent.createChooser(intent, "ফাইল খুলুন"));
        } catch (Exception e) {
            Toast.makeText(this, "ফাইলটি সেভ হয়েছে, উপযুক্ত অ্যাপ দিয়ে খুলুন", Toast.LENGTH_LONG).show();
        }
    }

    private void registerDownloadReceiver() {
        if (isReceiverRegistered) {
            return;
        }
        IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(onDownloadComplete, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            ContextCompat.registerReceiver(this, onDownloadComplete, filter, Context.RECEIVER_NOT_EXPORTED);
        }
        isReceiverRegistered = true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RUNTIME_PERMISSIONS && pendingPermissionRequest != null) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED) {
                pendingPermissionRequest.grant(pendingPermissionRequest.getResources());
            } else {
                pendingPermissionRequest.deny();
            }
            pendingPermissionRequest = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (isReceiverRegistered) {
            unregisterReceiver(onDownloadComplete);
            isReceiverRegistered = false;
        }
        super.onDestroy();
    }

    public class AndroidBridge {

        @JavascriptInterface
        public void pickContact() {
            runOnUiThread(() -> {
                if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.READ_CONTACTS)
                        != PackageManager.PERMISSION_GRANTED) {
                    ActivityCompat.requestPermissions(
                            MainActivity.this,
                            new String[]{Manifest.permission.READ_CONTACTS},
                            REQ_RUNTIME_PERMISSIONS
                    );
                    Toast.makeText(MainActivity.this, "Contacts পারমিশন দিন এবং আবার চাপুন", Toast.LENGTH_SHORT).show();
                    return;
                }
                contactPickerLauncher.launch(null);
            });
        }

        @JavascriptInterface
        public void saveAndOpenBase64File(String base64Data, String fileName, String mimeType) {
            if (base64Data == null || base64Data.isEmpty()) {
                return;
            }
            try {
                String cleanBase64 = base64Data.contains(",")
                        ? base64Data.substring(base64Data.indexOf(",") + 1)
                        : base64Data;
                byte[] bytes = Base64.decode(cleanBase64, Base64.DEFAULT);

                File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir != null && !dir.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                }

                String safeName = (fileName != null && !fileName.trim().isEmpty())
                        ? fileName.trim()
                        : "download_file.pdf";
                File outFile = new File(dir, safeName);

                try (FileOutputStream fos = new FileOutputStream(outFile)) {
                    fos.write(bytes);
                    fos.flush();
                }

                Uri contentUri = FileProvider.getUriForFile(
                        MainActivity.this,
                        getPackageName() + ".fileprovider",
                        outFile
                );
                runOnUiThread(() -> openFileWithIntent(contentUri, mimeType));
            } catch (IOException e) {
                runOnUiThread(() -> Toast.makeText(
                        MainActivity.this,
                        "ফাইল সেভ করতে সমস্যা হয়েছে",
                        Toast.LENGTH_SHORT
                ).show());
            }
        }
    }
}
