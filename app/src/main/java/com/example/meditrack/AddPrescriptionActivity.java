package com.example.meditrack;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import com.example.meditrack.cloud.ImageEncodingHelper;
import com.example.meditrack.cloud.NetworkUtils;
import com.example.meditrack.cloud.SyncManager;
import com.example.meditrack.util.NavigationHelper;
import com.example.meditrack.util.PrescriptionOcrParser;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Form to add a new prescription record with on-device ML Kit OCR auto-fill (Camera or Gallery),
 * offline Base64 image compression, SQLite persistence, and MongoDB Atlas cloud sync.
 */
public class AddPrescriptionActivity extends AppCompatActivity {

    private TextInputEditText etDoctorName, etDiagnosis, etDetails;
    private TextView tvOcrStatus;
    private MaterialButton btnSave, btnAttachImage, btnScanOcr;
    private ImageView ivPreview;

    private DatabaseHelper dbHelper;
    private int userId;
    private String selectedImageUri = null;
    private Uri pendingCameraUri = null;
    private boolean autoRunOcrOnGalleryPick = false;

    private final ExecutorService saveExecutor = Executors.newSingleThreadExecutor();
    private boolean isSaving = false;

    private final ActivityResultLauncher<Intent> imagePickerLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    Uri uri = result.getData().getData();
                    if (uri != null) {
                        try {
                            getContentResolver().takePersistableUriPermission(
                                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        } catch (SecurityException ignored) {
                        }
                        selectedImageUri = uri.toString();
                        ivPreview.setImageURI(uri);
                        ivPreview.setVisibility(View.VISIBLE);
                        if (autoRunOcrOnGalleryPick) {
                            runOnDeviceOcr(uri);
                        }
                    }
                }
            }
    );

    private final ActivityResultLauncher<Uri> cameraCaptureLauncher = registerForActivityResult(
            new ActivityResultContracts.TakePicture(),
            success -> {
                if (Boolean.TRUE.equals(success) && pendingCameraUri != null) {
                    selectedImageUri = pendingCameraUri.toString();
                    ivPreview.setImageURI(null);
                    ivPreview.setImageURI(pendingCameraUri);
                    ivPreview.setVisibility(View.VISIBLE);
                    runOnDeviceOcr(pendingCameraUri);
                }
            }
    );

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_add_prescription);
        NavigationHelper.setupBackAndMenu(this);

        dbHelper = DatabaseHelper.getInstance(this);
        SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
        userId = prefs.getInt(SyncManager.KEY_USER_ID, -1);

        etDoctorName = findViewById(R.id.et_doctor_name);
        etDiagnosis = findViewById(R.id.et_diagnosis);
        etDetails = findViewById(R.id.et_details);
        tvOcrStatus = findViewById(R.id.tv_ocr_status);
        btnSave = findViewById(R.id.btn_save_prescription);
        btnAttachImage = findViewById(R.id.btn_attach_image);
        btnScanOcr = findViewById(R.id.btn_scan_ocr);
        ivPreview = findViewById(R.id.iv_preview);

        btnSave.setOnClickListener(v -> savePrescription());
        btnAttachImage.setOnClickListener(v -> {
            autoRunOcrOnGalleryPick = true;
            openImagePicker();
        });
        btnScanOcr.setOnClickListener(v -> showOcrSourceChooser());
    }

    private void showOcrSourceChooser() {
        String[] options = new String[]{"Take Photo with Camera", "Pick Prescription from Gallery"};
        new AlertDialog.Builder(this)
                .setTitle("Scan Prescription (Offline OCR)")
                .setItems(options, (dialog, which) -> {
                    if (which == 0) {
                        launchCameraCapture();
                    } else {
                        autoRunOcrOnGalleryPick = true;
                        openImagePicker();
                    }
                })
                .show();
    }

    private void launchCameraCapture() {
        try {
            File dir = new File(getCacheDir(), "ocr_captures");
            if (!dir.exists()) dir.mkdirs();
            File photo = new File(dir, "rx_" + System.currentTimeMillis() + ".jpg");
            pendingCameraUri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", photo);
            cameraCaptureLauncher.launch(pendingCameraUri);
        } catch (Exception e) {
            Toast.makeText(this, "Camera unavailable, opening gallery instead.", Toast.LENGTH_SHORT).show();
            autoRunOcrOnGalleryPick = true;
            openImagePicker();
        }
    }

    private void openImagePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        imagePickerLauncher.launch(intent);
    }

    private void runOnDeviceOcr(Uri imageUri) {
        tvOcrStatus.setVisibility(View.VISIBLE);
        tvOcrStatus.setText("Scanning prescription text on-device...");
        try {
            InputImage image = InputImage.fromFilePath(this, imageUri);
            TextRecognizer recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
            recognizer.process(image)
                    .addOnSuccessListener(visionText -> {
                        String raw = visionText.getText();
                        PrescriptionOcrParser.ParsedPrescription parsed = PrescriptionOcrParser.parse(raw);

                        if (TextUtils.isEmpty(raw.trim())) {
                            tvOcrStatus.setText("No readable text detected — you can type manually.");
                            return;
                        }
                        if (!TextUtils.isEmpty(parsed.doctorName) && TextUtils.isEmpty(getText(etDoctorName))) {
                            etDoctorName.setText(parsed.doctorName);
                        }
                        if (!TextUtils.isEmpty(parsed.diagnosis) && TextUtils.isEmpty(getText(etDiagnosis))) {
                            etDiagnosis.setText(parsed.diagnosis);
                        }
                        if (!TextUtils.isEmpty(parsed.details)) {
                            etDetails.setText(parsed.details);
                        }
                        tvOcrStatus.setText("Auto-filled from prescription. Please review before saving.");
                        Toast.makeText(this, "Prescription scanned and auto-filled", Toast.LENGTH_SHORT).show();
                    })
                    .addOnFailureListener(e -> {
                        tvOcrStatus.setText("OCR could not read image: " + e.getMessage());
                    });
        } catch (IOException e) {
            tvOcrStatus.setText("Unable to load image for OCR.");
        }
    }

    private void savePrescription() {
        if (isSaving) return;

        String doctorName = getText(etDoctorName);
        String diagnosis = getText(etDiagnosis);
        String details = getText(etDetails);

        if (TextUtils.isEmpty(doctorName)) {
            etDoctorName.setError("Doctor's name is required");
            etDoctorName.requestFocus();
            return;
        }
        if (TextUtils.isEmpty(diagnosis)) {
            etDiagnosis.setError("Diagnosis is required");
            etDiagnosis.requestFocus();
            return;
        }
        if (TextUtils.isEmpty(details)) {
            etDetails.setError("Details are required");
            etDetails.requestFocus();
            return;
        }

        String date = new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(new Date());
        final String imageUriCopy = selectedImageUri;

        isSaving = true;
        btnSave.setEnabled(false);
        btnSave.setText("Saving...");

        saveExecutor.execute(() -> {
            String imageBase64 = null;
            if (imageUriCopy != null && !imageUriCopy.isEmpty()) {
                imageBase64 = ImageEncodingHelper.encodeUriToBase64(
                        AddPrescriptionActivity.this, Uri.parse(imageUriCopy));
            }

            long result = dbHelper.insertPrescription(
                    userId, doctorName, diagnosis, date, details, imageUriCopy, imageBase64);

            if (result != -1) {
                SyncManager.getInstance(AddPrescriptionActivity.this).syncCurrentUserAsync();
            }

            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (result != -1) {
                    String msg = NetworkUtils.isOnline(AddPrescriptionActivity.this)
                            ? "Prescription saved and syncing to cloud"
                            : "Prescription saved offline (will sync when online)";
                    Toast.makeText(AddPrescriptionActivity.this, msg, Toast.LENGTH_SHORT).show();
                    finish();
                } else {
                    isSaving = false;
                    btnSave.setEnabled(true);
                    btnSave.setText(getString(R.string.btn_save_prescription));
                    Toast.makeText(AddPrescriptionActivity.this,
                            "Failed to save. Please try again.", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private String getText(TextInputEditText editText) {
        return editText.getText() != null ? editText.getText().toString().trim() : "";
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        saveExecutor.shutdown();
    }
}
