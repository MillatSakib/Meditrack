package com.example.meditrack;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.example.meditrack.cloud.SyncManager;
import com.example.meditrack.util.NavigationHelper;
import com.google.android.material.button.MaterialButton;

import java.util.List;

/**
 * Displays saved prescriptions in a searchable ListView, backed by local SQLite
 * and automatically kept in sync with Cloud MongoDB Atlas.
 */
public class PrescriptionListActivity extends AppCompatActivity
        implements PrescriptionAdapter.OnPrescriptionDeleteListener, SyncManager.SyncListener {

    private EditText etSearch;
    private ListView lvPrescriptions;
    private TextView tvNoPrescriptions;
    private MaterialButton btnAddPrescription;

    private PrescriptionAdapter adapter;
    private DatabaseHelper dbHelper;
    private int userId;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_prescription_list);

        dbHelper = DatabaseHelper.getInstance(this);
        SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
        userId = prefs.getInt(SyncManager.KEY_USER_ID, -1);

        initViews();
        NavigationHelper.setupBackAndMenu(this);
        setupListeners();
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
    protected void onResume() {
        super.onResume();
        loadPrescriptions();
        SyncManager.getInstance(this).syncCurrentUserAsync();
    }

    @Override
    public void onSyncStateChanged(SyncManager.SyncState state, int pendingCount) {
        if (isFinishing() || isDestroyed()) return;
        if (state == SyncManager.SyncState.SYNCED) {
            loadPrescriptions();
        }
    }

    private void initViews() {
        etSearch = findViewById(R.id.et_search);
        lvPrescriptions = findViewById(R.id.lv_prescriptions);
        tvNoPrescriptions = findViewById(R.id.tv_no_prescriptions);
        btnAddPrescription = findViewById(R.id.btn_add_prescription);
    }

    private void setupListeners() {
        btnAddPrescription.setOnClickListener(v ->
                startActivity(new Intent(this, AddPrescriptionActivity.class)));

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (adapter != null) {
                    adapter.getFilter().filter(s);
                }
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
    }

    private void loadPrescriptions() {
        List<String[]> prescriptions = dbHelper.getPrescriptionListByUser(userId);

        if (prescriptions.isEmpty()) {
            tvNoPrescriptions.setVisibility(View.VISIBLE);
            lvPrescriptions.setVisibility(View.GONE);
        } else {
            tvNoPrescriptions.setVisibility(View.GONE);
            lvPrescriptions.setVisibility(View.VISIBLE);

            if (adapter == null) {
                adapter = new PrescriptionAdapter(this, prescriptions);
                adapter.setOnPrescriptionDeleteListener(this);
                lvPrescriptions.setAdapter(adapter);
            } else {
                adapter.updateData(prescriptions);
            }

            CharSequence currentFilter = etSearch.getText();
            if (currentFilter != null && currentFilter.length() > 0) {
                adapter.getFilter().filter(currentFilter);
            }
        }
    }

    @Override
    public void onDeleteClick(int rxId) {
        int rows = dbHelper.deletePrescription(rxId);
        if (rows > 0) {
            Toast.makeText(this, "Prescription deleted", Toast.LENGTH_SHORT).show();
            loadPrescriptions();
            SyncManager.getInstance(this).syncCurrentUserAsync();
        }
    }
}
