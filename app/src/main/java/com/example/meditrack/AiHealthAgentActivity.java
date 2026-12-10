package com.example.meditrack;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.AbsListView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import com.example.meditrack.cloud.ImageEncodingHelper;
import com.example.meditrack.cloud.NetworkUtils;
import com.example.meditrack.cloud.SyncManager;
import com.example.meditrack.util.AiMedicalMemoryEngine;
import com.example.meditrack.util.AppPreferencesHelper;
import com.example.meditrack.util.MediTrackAiEngine;
import com.example.meditrack.util.NavigationHelper;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Interactive Voice + Text AI Health Talking Agent.
 * Reads the patient's personal info (name, age, gender, medical ID), prescriptions,
 * medicines, vitals, adherence, and hydration records to deliver spoken & written guidance.
 */
public class AiHealthAgentActivity extends AppCompatActivity
        implements TextToSpeech.OnInitListener, SyncManager.SyncListener {

    private static final String[] GENDERS = new String[]{"Not Set", "Male", "Female", "Other"};
    private static final int MAX_PENDING_IMAGES = 5;

    private TextView tvModeBadge, tvPatientStrip, tvSpeakingBanner, tvAttachmentLabel;
    private ImageButton btnVoiceToggle, btnAiSettings, btnMic, btnAttach, btnClearAttachment, btnSend;
    private LinearLayout llAttachmentBar, llAttachmentThumbs;
    private EditText etInput;
    private ListView lvChat;

    private DatabaseHelper dbHelper;
    private int userId;
    private final List<AiChatAdapter.ChatMessage> chatMessages = new ArrayList<>();
    private AiChatAdapter chatAdapter;
    private final ExecutorService aiExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService memoryExecutor = Executors.newSingleThreadExecutor();

    private TextToSpeech textToSpeech;
    private boolean ttsReady = false;
    private boolean voiceOutputEnabled = true;
    private boolean isThinking = false;
    private volatile boolean userScrolledUp = false;
    private int currentScrollState = AbsListView.OnScrollListener.SCROLL_STATE_IDLE;
    private final List<Uri> pendingImageUris = new ArrayList<>();
    private Uri pendingCameraUri = null;
    private final List<JSONObject> conversationHistory = new ArrayList<>();

    private final ActivityResultLauncher<Intent> voiceInputLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    ArrayList<String> matches = result.getData()
                            .getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
                    if (matches != null && !matches.isEmpty()) {
                        String spoken = matches.get(0);
                        if (!TextUtils.isEmpty(spoken)) {
                            etInput.setText(spoken);
                            submitUserMessage(spoken);
                        }
                    }
                }
            }
    );

    private final ActivityResultLauncher<PickVisualMediaRequest> multiPhotoPickerLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.PickMultipleVisualMedia(MAX_PENDING_IMAGES),
                    uris -> {
                        if (uris != null && !uris.isEmpty()) {
                            for (Uri uri : uris) {
                                takePersistableReadPermissionQuietly(uri);
                            }
                            attachImageUris(uris);
                        }
                    }
            );

    private final ActivityResultLauncher<Intent> imagePickerLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    Intent data = result.getData();
                    List<Uri> picked = new ArrayList<>();
                    ClipData clip = data.getClipData();
                    if (clip != null) {
                        for (int i = 0; i < clip.getItemCount(); i++) {
                            Uri uri = clip.getItemAt(i).getUri();
                            if (uri != null) {
                                takePersistableReadPermissionQuietly(uri);
                                picked.add(uri);
                            }
                        }
                    } else if (data.getData() != null) {
                        Uri uri = data.getData();
                        takePersistableReadPermissionQuietly(uri);
                        picked.add(uri);
                    }
                    if (!picked.isEmpty()) {
                        attachImageUris(picked);
                    }
                }
            }
    );

    private final ActivityResultLauncher<Uri> cameraCaptureLauncher = registerForActivityResult(
            new ActivityResultContracts.TakePicture(),
            success -> {
                if (Boolean.TRUE.equals(success) && pendingCameraUri != null) {
                    List<Uri> single = new ArrayList<>();
                    single.add(pendingCameraUri);
                    attachImageUris(single);
                }
            }
    );

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ai_agent);
        NavigationHelper.setupBackAndMenu(this);

        dbHelper = DatabaseHelper.getInstance(this);
        SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
        userId = prefs.getInt(SyncManager.KEY_USER_ID, -1);
        if (userId == -1) {
            finish();
            return;
        }

        voiceOutputEnabled = AppPreferencesHelper.isAiVoiceEnabled(this);
        textToSpeech = new TextToSpeech(this, this);

        initViews();
        setupListeners();
        refreshContextStripAndMode();
        loadSavedConversationFromDb();
    }

    @Override
    protected void onStart() {
        super.onStart();
        SyncManager.getInstance(this).addListener(this);
    }

    @Override
    protected void onStop() {
        super.onStop();
        SyncManager.getInstance(this).removeListener(this);
    }

    @Override
    public void onSyncStateChanged(SyncManager.SyncState state, int pendingCount) {
        if (isFinishing() || isDestroyed() || isThinking) return;
        if (state == SyncManager.SyncState.SYNCED) {
            List<DatabaseHelper.AiChatMessageRecord> dbMsgs = dbHelper.getAiChatMessagesByUser(userId);
            if (!dbMsgs.isEmpty() && chatMessages.size() <= 1 && dbMsgs.size() >= chatMessages.size()) {
                loadSavedConversationFromDb();
            }
            refreshContextStripAndMode();
        }
    }

    private void loadSavedConversationFromDb() {
        List<DatabaseHelper.AiChatMessageRecord> saved = dbHelper.getAiChatMessagesByUser(userId);
        chatMessages.clear();
        if (saved.isEmpty()) {
            MediTrackAiEngine.PatientContext initialCtx = MediTrackAiEngine.loadPatientContext(this, userId);
            chatMessages.add(new AiChatAdapter.ChatMessage(
                    false, MediTrackAiEngine.buildInitialGreeting(initialCtx), false));
        } else {
            for (DatabaseHelper.AiChatMessageRecord rec : saved) {
                List<Uri> imgUris = new ArrayList<>();
                List<String> uriStrings = ImageEncodingHelper.deserializeStringList(rec.imageUri);
                if (!uriStrings.isEmpty()) {
                    for (String u : uriStrings) {
                        imgUris.add(Uri.parse(u));
                    }
                } else {
                    List<String> b64List = ImageEncodingHelper.deserializeStringList(rec.imageBase64);
                    for (int i = 0; i < b64List.size(); i++) {
                        String cached = ImageEncodingHelper.cacheBase64ToLocalFile(
                                this,
                                ImageEncodingHelper.cacheIdForIndex(rec.cloudId, i, b64List.size()),
                                b64List.get(i));
                        if (cached != null) imgUris.add(Uri.parse(cached));
                    }
                }
                boolean isUser = "user".equalsIgnoreCase(rec.role);
                chatMessages.add(new AiChatAdapter.ChatMessage(
                        isUser, rec.messageText, rec.isCloudAi, imgUris, false));
            }
        }
        synchronized (conversationHistory) {
            conversationHistory.clear();
            conversationHistory.addAll(MediTrackAiEngine.buildHistoryFromRecords(saved));
        }
        chatAdapter.notifyDataSetChanged();
        scrollToBottom();
    }

    private void initViews() {
        tvModeBadge = findViewById(R.id.tv_ai_mode_badge);
        tvPatientStrip = findViewById(R.id.tv_ai_patient_strip);
        tvSpeakingBanner = findViewById(R.id.tv_ai_speaking_banner);
        btnVoiceToggle = findViewById(R.id.btn_ai_voice_toggle);
        btnAiSettings = findViewById(R.id.btn_ai_settings);
        btnMic = findViewById(R.id.btn_ai_mic);
        btnAttach = findViewById(R.id.btn_ai_attach);
        btnClearAttachment = findViewById(R.id.btn_ai_clear_attachment);
        llAttachmentBar = findViewById(R.id.ll_ai_attachment_bar);
        llAttachmentThumbs = findViewById(R.id.ll_ai_attachment_thumbs);
        tvAttachmentLabel = findViewById(R.id.tv_ai_attachment_label);
        btnSend = findViewById(R.id.btn_ai_send);
        etInput = findViewById(R.id.et_ai_input);
        lvChat = findViewById(R.id.lv_ai_chat);

        chatAdapter = new AiChatAdapter(this, chatMessages);
        chatAdapter.setOnSpeakClickListener(this::speakTextNow);
        chatAdapter.setOnImageClickListener(this::showImagePreviewDialog);
        lvChat.setAdapter(chatAdapter);
        lvChat.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
                currentScrollState = scrollState;
                if (scrollState == SCROLL_STATE_TOUCH_SCROLL || scrollState == SCROLL_STATE_FLING) {
                    userScrolledUp = !isListAtBottom();
                } else if (scrollState == SCROLL_STATE_IDLE && isListAtBottom()) {
                    userScrolledUp = false;
                }
            }

            @Override
            public void onScroll(AbsListView view, int firstVisibleItem, int visibleItemCount, int totalItemCount) {
                if (currentScrollState != SCROLL_STATE_IDLE) {
                    userScrolledUp = !isListAtBottom();
                }
            }
        });
        updateVoiceToggleIcon();
    }

    private void setupListeners() {
        btnVoiceToggle.setOnClickListener(v -> {
            voiceOutputEnabled = !voiceOutputEnabled;
            AppPreferencesHelper.setAiVoiceEnabled(this, voiceOutputEnabled);
            updateVoiceToggleIcon();
            if (!voiceOutputEnabled) {
                stopSpeaking();
            }
            Toast.makeText(this, voiceOutputEnabled ? "Voice reply enabled" : "Voice reply muted",
                    Toast.LENGTH_SHORT).show();
        });

        btnAiSettings.setOnClickListener(v -> showCloudflareSettingsDialog());
        tvModeBadge.setOnClickListener(v -> showCloudflareSettingsDialog());
        tvPatientStrip.setOnClickListener(v -> showMemorySummaryDialog());
        findViewById(R.id.btn_ai_update_info).setOnClickListener(v -> showBasicInfoDialog());
        tvSpeakingBanner.setOnClickListener(v -> stopSpeaking());

        btnMic.setOnClickListener(v -> startVoiceRecognition());
        btnAttach.setOnClickListener(v -> showImageSourceChooser());
        findViewById(R.id.btn_ai_add_more_photos).setOnClickListener(v -> showImageSourceChooser());
        btnClearAttachment.setOnClickListener(v -> clearPendingImages());
        btnSend.setOnClickListener(v -> {
            String msg = etInput.getText() != null ? etInput.getText().toString().trim() : "";
            if (!TextUtils.isEmpty(msg) || !pendingImageUris.isEmpty()) {
                submitUserMessage(msg);
            }
        });

        etInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                String msg = etInput.getText() != null ? etInput.getText().toString().trim() : "";
                if (!TextUtils.isEmpty(msg) || !pendingImageUris.isEmpty()) {
                    submitUserMessage(msg);
                }
                return true;
            }
            return false;
        });

        findViewById(R.id.chip_ai_checkup).setOnClickListener(v ->
                submitUserMessage("Give me a full health checkup summary based on my profile, medicines, prescriptions, and vitals."));
        findViewById(R.id.chip_ai_meds).setOnClickListener(v ->
                submitUserMessage("Review my active medicines, meal timings, and allergy safety."));
        findViewById(R.id.chip_ai_rx).setOnClickListener(v ->
                submitUserMessage("Review my saved prescriptions and doctor diagnosis."));
        findViewById(R.id.chip_ai_vitals).setOnClickListener(v ->
                submitUserMessage("Analyze my latest blood pressure, blood sugar, and other vitals."));
        findViewById(R.id.chip_ai_lifestyle).setOnClickListener(v ->
                submitUserMessage("Give me personalized diet, water, and lifestyle suggestions for my age, gender, and conditions."));
        findViewById(R.id.chip_ai_profile).setOnClickListener(v ->
                submitUserMessage("Show my basic personal and medical profile info."));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshContextStripAndMode();
    }

    private void refreshContextStripAndMode() {
        MediTrackAiEngine.PatientContext ctx = MediTrackAiEngine.loadPatientContext(this, userId);
        String ageText = ctx.age > 0 ? ctx.age + "y" : "Age?";
        String genderText = !ctx.gender.isEmpty() ? ctx.gender : "Gender?";
        String heightText = !ctx.getFormattedHeight().isEmpty() ? ctx.getFormattedHeight() : "Height?";
        tvPatientStrip.setText(ctx.name + " • " + ageText + " • " + genderText + " • " + heightText
                + " • " + ctx.medicines.size() + " Meds • " + ctx.prescriptions.size() + " Rx • "
                + ctx.vitals.size() + " Vitals");

        boolean hasAccountId = !AppPreferencesHelper.getCloudflareAccountId(this).isEmpty();
        boolean hasToken = !AppPreferencesHelper.getCloudflareApiToken(this).isEmpty();
        if (hasAccountId && hasToken && NetworkUtils.isOnline(this)) {
            tvModeBadge.setText("Talking Health Assistant • Cloud Active");
        } else if (hasToken && !hasAccountId) {
            tvModeBadge.setText("Account ID Needed • Open Settings");
        } else {
            tvModeBadge.setText("Talking Health Assistant • Offline Mode");
        }
    }

    private void submitUserMessage(String userText) {
        if (isThinking) return;
        String trimmed = userText != null ? userText.trim() : "";
        List<Uri> attachedUris = new ArrayList<>(pendingImageUris);
        if (trimmed.isEmpty() && attachedUris.isEmpty()) return;

        int attachCount = attachedUris.size();
        String displayPrompt = !trimmed.isEmpty()
                ? trimmed
                : (attachCount > 1
                ? "Analyze these " + attachCount + " uploaded photos"
                : "Analyze this uploaded photo");
        String enginePrompt = !trimmed.isEmpty()
                ? trimmed
                : (attachCount > 1
                ? "Please analyze all " + attachCount + " uploaded medical photos together, explain all visible details clearly, and check my MediTrack records."
                : "Please analyze this uploaded medical photo, explain what it shows clearly, and check my MediTrack records.");

        etInput.setText("");
        clearPendingImages();
        stopSpeaking();

        chatMessages.add(new AiChatAdapter.ChatMessage(true, displayPrompt, false, attachedUris, false));

        boolean expectCloud = AppPreferencesHelper.hasCloudflareCredentials(this) && NetworkUtils.isOnline(this);
        String initialBotStatus = attachCount > 1
                ? "Uploading " + attachCount + " photos…"
                : (attachCount == 1 ? "Uploading photo…" : "Thinking…");
        AiChatAdapter.ChatMessage streamingMsg = new AiChatAdapter.ChatMessage(
                false,
                initialBotStatus,
                expectCloud,
                (List<Uri>) null,
                true
        );
        userScrolledUp = false;
        chatMessages.add(streamingMsg);
        chatAdapter.notifyDataSetChanged();
        scrollToBottom();

        isThinking = true;
        btnSend.setEnabled(false);

        aiExecutor.execute(() -> {
            List<String> imageBase64List = new ArrayList<>();
            int failedCount = 0;
            for (Uri uri : attachedUris) {
                String b64 = ImageEncodingHelper.encodeUriToBase64(AiHealthAgentActivity.this, uri);
                if (b64 != null && !b64.isEmpty()) {
                    imageBase64List.add(b64);
                } else {
                    failedCount++;
                }
            }
            if (failedCount > 0) {
                final int skipped = failedCount;
                runOnUiThread(() -> Toast.makeText(
                        AiHealthAgentActivity.this,
                        skipped == attachedUris.size()
                                ? "Could not read selected image(s)."
                                : skipped + " selected image(s) could not be read.",
                        Toast.LENGTH_SHORT).show());
            }

            MediTrackAiEngine.PatientContext patientCtx =
                    MediTrackAiEngine.loadPatientContext(AiHealthAgentActivity.this, userId);

            MediTrackAiEngine.StreamListener streamListener = new MediTrackAiEngine.StreamListener() {
                @Override
                public void onStatusUpdate(String statusText) {
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed() || !streamingMsg.isStreaming) return;
                        streamingMsg.text = statusText;
                        int idx = chatMessages.indexOf(streamingMsg);
                        if (!chatAdapter.updateVisibleBotMessageText(lvChat, idx, statusText)) {
                            chatAdapter.notifyDataSetChanged();
                        }
                        scrollToBottomIfFollowing();
                    });
                }

                @Override
                public void onContentDelta(String partialFullText) {
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed() || !streamingMsg.isStreaming) return;
                        if (!partialFullText.equals(streamingMsg.text)) {
                            streamingMsg.text = partialFullText;
                            streamingMsg.isCloudAi = true;
                            int idx = chatMessages.indexOf(streamingMsg);
                            chatAdapter.updateVisibleBotMessageText(lvChat, idx, partialFullText);
                            scrollToBottomIfFollowing();
                        }
                    });
                }
            };

            MediTrackAiEngine.AiReply reply;
            synchronized (conversationHistory) {
                List<DatabaseHelper.AiChatMessageRecord> recentRecords = dbHelper.getLastNAiChatMessages(
                        userId, AiMedicalMemoryEngine.MAX_RECENT_MESSAGES_IN_CONTEXT);
                conversationHistory.clear();
                conversationHistory.addAll(MediTrackAiEngine.buildHistoryFromRecords(recentRecords));

                reply = MediTrackAiEngine.generateReply(
                        AiHealthAgentActivity.this,
                        userId,
                        patientCtx,
                        enginePrompt,
                        imageBase64List,
                        conversationHistory,
                        streamListener
                );
            }

            // Persist this completed conversation turn locally so it survives restarts and syncs across devices
            long userTs = System.currentTimeMillis();
            List<String> cachedUris = new ArrayList<>();
            if (!imageBase64List.isEmpty()) {
                String msgImgId = UUID.randomUUID().toString();
                for (int i = 0; i < imageBase64List.size(); i++) {
                    String cached = ImageEncodingHelper.cacheBase64ToLocalFile(
                            AiHealthAgentActivity.this,
                            ImageEncodingHelper.cacheIdForIndex(msgImgId, i, imageBase64List.size()),
                            imageBase64List.get(i)
                    );
                    if (cached != null && !cached.isEmpty()) {
                        cachedUris.add(cached);
                    }
                }
            }
            if (cachedUris.isEmpty() && !attachedUris.isEmpty()) {
                for (Uri uri : attachedUris) {
                    cachedUris.add(uri.toString());
                }
            }
            String savedImageUri = ImageEncodingHelper.serializeStringList(cachedUris);
            String savedImageBase64 = ImageEncodingHelper.serializeStringList(imageBase64List);
            dbHelper.insertAiChatMessage(userId, "user", displayPrompt, false, savedImageUri, savedImageBase64, userTs);
            dbHelper.insertAiChatMessage(userId, "assistant", reply.text, reply.usedCloudAi, "", "", userTs + 1);

            final boolean hadImages = !imageBase64List.isEmpty();
            memoryExecutor.execute(() -> {
                try {
                    DatabaseHelper.AiConversationSummaryRecord prevSummary =
                            dbHelper.getAiConversationSummary(userId);
                    AiMedicalMemoryEngine.MemoryUpdateResult updatedMem =
                            AiMedicalMemoryEngine.updateMemoryAfterTurn(
                                    AiHealthAgentActivity.this,
                                    patientCtx,
                                    prevSummary,
                                    displayPrompt,
                                    reply.text,
                                    hadImages
                            );
                    dbHelper.saveAiConversationSummary(
                            userId,
                            updatedMem.rollingSummary,
                            updatedMem.pinnedFactsJson,
                            updatedMem.turnCount
                    );
                } finally {
                    SyncManager.getInstance(AiHealthAgentActivity.this).syncCurrentUserAsync();
                }
            });

            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                isThinking = false;
                btnSend.setEnabled(true);
                if (reply.dataMutated || reply.rolledBack) {
                    refreshContextStripAndMode();
                }
                if (!reply.rolledBack && reply.toolsExecuted.contains("update_app_settings")) {
                    voiceOutputEnabled = AppPreferencesHelper.isAiVoiceEnabled(AiHealthAgentActivity.this);
                    updateVoiceToggleIcon();
                    AppPreferencesHelper.applySavedPreferences(AiHealthAgentActivity.this);
                }
                if (reply.rolledBack) {
                    Toast.makeText(AiHealthAgentActivity.this,
                            "Safety check triggered — changes rolled back safely.",
                            Toast.LENGTH_LONG).show();
                } else if (reply.cloudError != null && !reply.cloudError.trim().isEmpty()) {
                    Toast.makeText(AiHealthAgentActivity.this,
                            "Cloud AI fallback: " + reply.cloudError,
                            Toast.LENGTH_LONG).show();
                } else if (!reply.usedCloudAi
                        && !AppPreferencesHelper.getCloudflareApiToken(AiHealthAgentActivity.this).isEmpty()
                        && AppPreferencesHelper.getCloudflareAccountId(AiHealthAgentActivity.this).isEmpty()) {
                    Toast.makeText(AiHealthAgentActivity.this,
                            "Cloud Account ID missing — open Settings to enable Cloud AI",
                            Toast.LENGTH_LONG).show();
                }

                streamingMsg.text = reply.text;
                streamingMsg.isCloudAi = reply.usedCloudAi;
                streamingMsg.isStreaming = false;
                chatAdapter.notifyDataSetChanged();
                scrollToBottomIfFollowing();
                if (voiceOutputEnabled) {
                    speakTextNow(reply.text);
                }
            });
        });
    }

    private void showImageSourceChooser() {
        if (pendingImageUris.size() >= MAX_PENDING_IMAGES) {
            Toast.makeText(this,
                    "Maximum " + MAX_PENDING_IMAGES + " photos per message reached.",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        String[] options = new String[]{
                "Take Photo with Camera",
                "Choose Multiple Photos from Gallery",
                "Browse Multiple Image Files"
        };
        new AlertDialog.Builder(this)
                .setTitle("Upload Medical Photos (" + pendingImageUris.size() + "/" + MAX_PENDING_IMAGES + ")")
                .setItems(options, (dialog, which) -> {
                    if (which == 0) {
                        launchCameraCapture();
                    } else if (which == 1) {
                        openGalleryMultiPicker();
                    } else {
                        openDocumentMultiPicker();
                    }
                })
                .show();
    }

    private void launchCameraCapture() {
        try {
            File dir = new File(getCacheDir(), "ocr_captures");
            if (!dir.exists()) dir.mkdirs();
            File photo = new File(dir, "ai_" + System.currentTimeMillis() + ".jpg");
            pendingCameraUri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", photo);
            cameraCaptureLauncher.launch(pendingCameraUri);
        } catch (Exception e) {
            Toast.makeText(this, "Camera unavailable, opening gallery instead.", Toast.LENGTH_SHORT).show();
            openGalleryMultiPicker();
        }
    }

    private void openGalleryMultiPicker() {
        try {
            multiPhotoPickerLauncher.launch(new PickVisualMediaRequest.Builder()
                    .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)
                    .build());
        } catch (Exception e) {
            openDocumentMultiPicker();
        }
    }

    private void openDocumentMultiPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        imagePickerLauncher.launch(intent);
    }

    private void takePersistableReadPermissionQuietly(Uri uri) {
        if (uri == null) return;
        try {
            getContentResolver().takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
        }
    }

    private void attachImageUris(List<Uri> uris) {
        if (uris == null || uris.isEmpty()) return;
        boolean hitLimit = false;
        for (Uri uri : uris) {
            if (uri == null) continue;
            if (pendingImageUris.contains(uri)) continue;
            if (pendingImageUris.size() >= MAX_PENDING_IMAGES) {
                hitLimit = true;
                break;
            }
            pendingImageUris.add(uri);
        }
        if (hitLimit) {
            Toast.makeText(this,
                    "Up to " + MAX_PENDING_IMAGES + " photos can be sent at once.",
                    Toast.LENGTH_SHORT).show();
        }
        renderPendingAttachmentBar();
    }

    private void renderPendingAttachmentBar() {
        if (llAttachmentBar == null || llAttachmentThumbs == null) return;
        llAttachmentThumbs.removeAllViews();
        if (pendingImageUris.isEmpty()) {
            llAttachmentBar.setVisibility(View.GONE);
            return;
        }
        int count = pendingImageUris.size();
        if (tvAttachmentLabel != null) {
            tvAttachmentLabel.setText(count == 1
                    ? "1 photo attached — ask or tap Send"
                    : count + " photos attached — ask or tap Send");
        }
        float density = getResources().getDisplayMetrics().density;
        int thumbSizePx = Math.round(58 * density);
        int gapPx = Math.round(8 * density);
        int closeSizePx = Math.round(18 * density);

        for (int i = 0; i < count; i++) {
            final Uri uri = pendingImageUris.get(i);
            FrameLayout cell = new FrameLayout(this);
            LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(thumbSizePx, thumbSizePx);
            if (i < count - 1) cellLp.setMarginEnd(gapPx);
            cell.setLayoutParams(cellLp);

            ImageView iv = new ImageView(this);
            iv.setLayoutParams(new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            iv.setBackgroundResource(R.drawable.bg_card);
            iv.setPadding(Math.round(2 * density), Math.round(2 * density),
                    Math.round(2 * density), Math.round(2 * density));
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageURI(uri);
            iv.setOnClickListener(v -> showImagePreviewDialog(uri));
            cell.addView(iv);

            TextView removeBadge = new TextView(this);
            FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(closeSizePx, closeSizePx);
            badgeLp.gravity = Gravity.END | Gravity.TOP;
            badgeLp.setMargins(0, Math.round(2 * density), Math.round(2 * density), 0);
            removeBadge.setLayoutParams(badgeLp);
            removeBadge.setGravity(Gravity.CENTER);
            removeBadge.setText("×");
            removeBadge.setTextSize(12);
            removeBadge.setTextColor(Color.WHITE);
            removeBadge.setBackgroundColor(Color.argb(190, 20, 20, 20));
            removeBadge.setContentDescription("Remove attached photo");
            removeBadge.setOnClickListener(v -> {
                pendingImageUris.remove(uri);
                renderPendingAttachmentBar();
            });
            cell.addView(removeBadge);

            llAttachmentThumbs.addView(cell);
        }
        llAttachmentBar.setVisibility(View.VISIBLE);
    }

    private void showImagePreviewDialog(Uri uri) {
        if (uri == null || isFinishing() || isDestroyed()) return;
        ImageView preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = Math.round(12 * getResources().getDisplayMetrics().density);
        preview.setPadding(pad, pad, pad, pad);
        preview.setImageURI(uri);
        new AlertDialog.Builder(this)
                .setView(preview)
                .setPositiveButton("Close", null)
                .show();
    }

    private void clearPendingImages() {
        pendingImageUris.clear();
        if (llAttachmentThumbs != null) {
            llAttachmentThumbs.removeAllViews();
        }
        if (llAttachmentBar != null) {
            llAttachmentBar.setVisibility(View.GONE);
        }
    }

    private void addBotMessage(String text, boolean isCloudAi, boolean speakAloud) {
        chatMessages.add(new AiChatAdapter.ChatMessage(false, text, isCloudAi));
        chatAdapter.notifyDataSetChanged();
        scrollToBottom();
        if (speakAloud) {
            speakTextNow(text);
        }
    }

    private boolean isListAtBottom() {
        int count = chatAdapter.getCount();
        if (count == 0 || lvChat.getChildCount() == 0) return true;
        int lastVisible = lvChat.getLastVisiblePosition();
        if (lastVisible < count - 1) return false;
        View lastChild = lvChat.getChildAt(lvChat.getChildCount() - 1);
        return lastChild.getBottom() <= lvChat.getHeight() - lvChat.getPaddingBottom() + 56;
    }

    private void scrollToBottom() {
        lvChat.post(() -> {
            if (chatAdapter.getCount() > 0) {
                lvChat.setSelectionFromTop(chatAdapter.getCount() - 1, -100000);
            }
        });
    }

    private void scrollToBottomIfFollowing() {
        if (userScrolledUp || currentScrollState != AbsListView.OnScrollListener.SCROLL_STATE_IDLE) {
            return;
        }
        scrollToBottom();
    }

    private void startVoiceRecognition() {
        stopSpeaking();
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault());
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to MediTrack AI (health, age, medicines, vitals)...");
        try {
            voiceInputLauncher.launch(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this,
                    "Voice recognition service not available on this device. Please type your question.",
                    Toast.LENGTH_LONG).show();
            etInput.requestFocus();
        }
    }

    @Override
    public void onInit(int status) {
        if (status == TextToSpeech.SUCCESS) {
            int langResult = textToSpeech.setLanguage(Locale.US);
            ttsReady = langResult != TextToSpeech.LANG_MISSING_DATA
                    && langResult != TextToSpeech.LANG_NOT_SUPPORTED;
            if (!ttsReady) {
                int fallback = textToSpeech.setLanguage(Locale.getDefault());
                ttsReady = fallback != TextToSpeech.LANG_MISSING_DATA
                        && fallback != TextToSpeech.LANG_NOT_SUPPORTED;
            }
            textToSpeech.setSpeechRate(1.0f);
            textToSpeech.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(String utteranceId) {
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            tvSpeakingBanner.setVisibility(View.VISIBLE);
                        }
                    });
                }

                @Override
                public void onDone(String utteranceId) {
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            tvSpeakingBanner.setVisibility(View.GONE);
                        }
                    });
                }

                @Override
                public void onError(String utteranceId) {
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            tvSpeakingBanner.setVisibility(View.GONE);
                        }
                    });
                }
            });
        }
    }

    private void speakTextNow(String rawText) {
        if (!ttsReady || textToSpeech == null) {
            return;
        }
        String speakable = MediTrackAiEngine.toSpeakableText(rawText);
        if (speakable.isEmpty()) return;

        if (MediTrackAiEngine.containsBengaliScript(speakable)) {
            int bnBd = textToSpeech.setLanguage(new Locale("bn", "BD"));
            if (bnBd == TextToSpeech.LANG_MISSING_DATA || bnBd == TextToSpeech.LANG_NOT_SUPPORTED) {
                int bnIn = textToSpeech.setLanguage(new Locale("bn", "IN"));
                if (bnIn == TextToSpeech.LANG_MISSING_DATA || bnIn == TextToSpeech.LANG_NOT_SUPPORTED) {
                    textToSpeech.setLanguage(Locale.US);
                }
            }
        } else {
            textToSpeech.setLanguage(Locale.US);
        }

        textToSpeech.speak(speakable, TextToSpeech.QUEUE_FLUSH, null, "meditrack_ai_" + System.currentTimeMillis());
    }

    private void stopSpeaking() {
        if (textToSpeech != null) {
            textToSpeech.stop();
        }
        if (tvSpeakingBanner != null) {
            tvSpeakingBanner.setVisibility(View.GONE);
        }
    }

    private void updateVoiceToggleIcon() {
        btnVoiceToggle.setImageResource(voiceOutputEnabled ? R.drawable.ic_volume_on : R.drawable.ic_volume_off);
    }

    private void showBasicInfoDialog() {
        DatabaseHelper.UserRecord user = dbHelper.getUserRecord(userId);
        if (user == null) return;

        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        form.setPadding(pad, pad / 2, pad, 0);

        EditText etName = new EditText(this);
        etName.setHint("Full Name");
        etName.setText(user.name);
        form.addView(etName);

        EditText etAge = new EditText(this);
        etAge.setHint("Age (years)");
        etAge.setInputType(InputType.TYPE_CLASS_NUMBER);
        if (user.age > 0) etAge.setText(String.valueOf(user.age));
        form.addView(etAge);

        LinearLayout heightRow = new LinearLayout(this);
        heightRow.setOrientation(LinearLayout.HORIZONTAL);
        EditText etHeightFt = new EditText(this);
        etHeightFt.setHint("Height (ft)");
        etHeightFt.setInputType(InputType.TYPE_CLASS_NUMBER);
        if (user.heightFt > 0) etHeightFt.setText(String.valueOf(user.heightFt));
        heightRow.addView(etHeightFt, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        EditText etHeightIn = new EditText(this);
        etHeightIn.setHint("Height (in)");
        etHeightIn.setInputType(InputType.TYPE_CLASS_NUMBER);
        if (user.heightFt > 0 || user.heightIn > 0) etHeightIn.setText(String.valueOf(user.heightIn));
        heightRow.addView(etHeightIn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        form.addView(heightRow);

        Spinner spGender = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item, GENDERS);
        spGender.setAdapter(adapter);
        for (int i = 1; i < GENDERS.length; i++) {
            if (GENDERS[i].equalsIgnoreCase(user.gender)) {
                spGender.setSelection(i);
                break;
            }
        }
        form.addView(spGender);

        new AlertDialog.Builder(this)
                .setTitle("Basic Health Info (for AI)")
                .setMessage("Update Name, Age, Height (ft/in) & Gender for personalized advice:")
                .setView(form)
                .setPositiveButton("Save", (d, w) -> {
                    String name = etName.getText().toString().trim();
                    String ageStr = etAge.getText().toString().trim();
                    String ftStr = etHeightFt.getText().toString().trim();
                    String inStr = etHeightIn.getText().toString().trim();
                    int age = 0;
                    if (!TextUtils.isEmpty(ageStr)) {
                        try {
                            age = Integer.parseInt(ageStr);
                            if (age < 1 || age > 120) {
                                Toast.makeText(this, "Please enter age between 1 and 120", Toast.LENGTH_SHORT).show();
                                return;
                            }
                        } catch (NumberFormatException e) {
                            Toast.makeText(this, "Invalid age", Toast.LENGTH_SHORT).show();
                            return;
                        }
                    }
                    int heightFt = 0;
                    if (!TextUtils.isEmpty(ftStr)) {
                        try {
                            heightFt = Integer.parseInt(ftStr);
                            if (heightFt < 1 || heightFt > 8) {
                                Toast.makeText(this, "Please enter height feet between 1 and 8", Toast.LENGTH_SHORT).show();
                                return;
                            }
                        } catch (NumberFormatException e) {
                            Toast.makeText(this, "Invalid feet value", Toast.LENGTH_SHORT).show();
                            return;
                        }
                    }
                    int heightIn = 0;
                    if (!TextUtils.isEmpty(inStr)) {
                        try {
                            heightIn = Integer.parseInt(inStr);
                            if (heightIn < 0 || heightIn > 11) {
                                Toast.makeText(this, "Please enter inches between 0 and 11", Toast.LENGTH_SHORT).show();
                                return;
                            }
                        } catch (NumberFormatException e) {
                            Toast.makeText(this, "Invalid inches value", Toast.LENGTH_SHORT).show();
                            return;
                        }
                    }
                    String gender = spGender.getSelectedItem().toString();
                    if ("Not Set".equals(gender)) gender = "";

                    dbHelper.updateUserBasicDemographics(userId, name, age, gender, heightFt, heightIn);
                    if (!TextUtils.isEmpty(name)) {
                        getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE)
                                .edit().putString(SyncManager.KEY_USER_NAME, name).apply();
                    }
                    SyncManager.getInstance(this).syncCurrentUserAsync();
                    refreshContextStripAndMode();
                    Toast.makeText(this, "Info updated and synced", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showCloudflareSettingsDialog() {
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);

        TextView tvAccLabel = new TextView(this);
        tvAccLabel.setText("Cloudflare Account ID");
        tvAccLabel.setTextSize(12);
        box.addView(tvAccLabel);

        EditText etAccountId = new EditText(this);
        etAccountId.setHint("e.g. a1b2c3d4e5f6...");
        etAccountId.setText(AppPreferencesHelper.getCloudflareAccountId(this));
        etAccountId.setSingleLine(true);
        box.addView(etAccountId, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView tvTokenLabel = new TextView(this);
        tvTokenLabel.setText("Cloudflare Workers AI API Token");
        tvTokenLabel.setTextSize(12);
        tvTokenLabel.setPadding(0, pad / 2, 0, 0);
        box.addView(tvTokenLabel);

        EditText etApiToken = new EditText(this);
        etApiToken.setHint("Paste Cloudflare API Token");
        etApiToken.setText(AppPreferencesHelper.getCloudflareApiToken(this));
        etApiToken.setSingleLine(true);
        box.addView(etApiToken, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this)
                .setTitle("AI Engine Settings")
                .setMessage("Configure Cloud AI credentials for smart health reasoning and record updates, or leave blank for offline health mode.")
                .setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    AppPreferencesHelper.setCloudflareAccountId(this, etAccountId.getText().toString());
                    AppPreferencesHelper.setCloudflareApiToken(this, etApiToken.getText().toString());
                    synchronized (conversationHistory) {
                        conversationHistory.clear();
                    }
                    refreshContextStripAndMode();
                    Toast.makeText(this, "AI settings updated", Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("Clear Keys", (d, w) -> {
                    AppPreferencesHelper.setCloudflareAccountId(this, "");
                    AppPreferencesHelper.setCloudflareApiToken(this, "");
                    synchronized (conversationHistory) {
                        conversationHistory.clear();
                    }
                    refreshContextStripAndMode();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showMemorySummaryDialog() {
        DatabaseHelper.AiConversationSummaryRecord rec = dbHelper.getAiConversationSummary(userId);
        List<AiMedicalMemoryEngine.ClinicalFact> facts =
                AiMedicalMemoryEngine.parseFactsJson(rec.pinnedFactsJson);

        StringBuilder msg = new StringBuilder();
        msg.append("Summarized Turns: ").append(rec.turnCount).append("\n\n");
        msg.append("Pinned High-Attention Medical Facts:\n");
        if (facts.isEmpty()) {
            msg.append("- None extracted yet.\n");
        } else {
            for (AiMedicalMemoryEngine.ClinicalFact f : facts) {
                msg.append("- [").append(f.category.toUpperCase(Locale.US))
                        .append(" • ").append(String.format(Locale.US, "%.2f", f.attentionScore))
                        .append("] ").append(f.fact).append("\n");
            }
        }
        msg.append("\nFull Conversation Rolling Summary:\n");
        msg.append(rec.rollingSummary != null && !rec.rollingSummary.trim().isEmpty()
                ? rec.rollingSummary
                : "No conversation summary generated yet.");

        new AlertDialog.Builder(this)
                .setTitle("Clinical Memory and Summary")
                .setMessage(msg.toString())
                .setPositiveButton("Close", null)
                .setNeutralButton("Clear Chat", (d, w) -> {
                    dbHelper.clearAiChatForUser(userId);
                    SyncManager.getInstance(this).syncCurrentUserAsync();
                    loadSavedConversationFromDb();
                    Toast.makeText(this, "Chat history and summary cleared", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopSpeaking();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (textToSpeech != null) {
            textToSpeech.stop();
            textToSpeech.shutdown();
        }
        aiExecutor.shutdown();
        memoryExecutor.shutdown();
    }
}