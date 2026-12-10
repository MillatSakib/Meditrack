package com.example.meditrack;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.telephony.SmsManager;
import android.text.TextUtils;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.example.meditrack.cloud.SyncManager;
import com.example.meditrack.util.NavigationHelper;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.switchmaterial.SwitchMaterial;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Emergency SOS & Medical ID Card screen:
 * displays Blood Group, Drug Allergies, Chronic Conditions & Active Medications,
 * lets user toggle Caregiver Missed-Dose SMS alerts, sends SOS SMS with GPS & Medical ID,
 * and initiates direct emergency calls.
 */
public class EmergencyContactActivity extends AppCompatActivity implements LocationListener {

    private static final int SMS_PERMISSION_CODE = 200;
    private static final int CALL_PERMISSION_CODE = 201;
    private static final int LOCATION_PERMISSION_CODE = 202;
    private static final int CAREGIVER_SMS_CODE = 203;

    private TextView tvEmergencyContact, tvLocationInfo;
    private TextView tvMedIdBlood, tvMedIdPatient, tvMedIdAllergies, tvMedIdConditions, tvMedIdMeds;
    private SwitchMaterial swCaregiverAlert;
    private MaterialButton btnSendSms, btnCall;

    private DatabaseHelper dbHelper;
    private LocationManager locationManager;

    private DatabaseHelper.UserRecord currentUser;
    private String emergencyContact;
    private int userId;
    private double latitude = 0.0;
    private double longitude = 0.0;
    private boolean locationFetched = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_emergency_contact);
        NavigationHelper.setupBackAndMenu(this);

        dbHelper = DatabaseHelper.getInstance(this);
        SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
        userId = prefs.getInt(SyncManager.KEY_USER_ID, -1);

        tvEmergencyContact = findViewById(R.id.tv_emergency_contact);
        tvLocationInfo = findViewById(R.id.tv_location_info);
        tvMedIdBlood = findViewById(R.id.tv_med_id_blood);
        tvMedIdPatient = findViewById(R.id.tv_med_id_patient);
        tvMedIdAllergies = findViewById(R.id.tv_med_id_allergies);
        tvMedIdConditions = findViewById(R.id.tv_med_id_conditions);
        tvMedIdMeds = findViewById(R.id.tv_med_id_meds);
        swCaregiverAlert = findViewById(R.id.sw_sos_caregiver_alert);
        btnSendSms = findViewById(R.id.btn_send_sms);
        btnCall = findViewById(R.id.btn_call);

        locationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);

        findViewById(R.id.btn_edit_medical_id).setOnClickListener(v ->
                startActivity(new Intent(this, ProfileActivity.class)));

        btnSendSms.setOnClickListener(v -> handleSendSms());
        btnCall.setOnClickListener(v -> handleCall());

        swCaregiverAlert.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!buttonView.isPressed()) return;
            if (isChecked && ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.SEND_SMS}, CAREGIVER_SMS_CODE);
            }
            dbHelper.updateCaregiverAlertPreference(userId, isChecked);
            SyncManager.getInstance(this).syncCurrentUserAsync();
            Toast.makeText(this, isChecked
                    ? "Caregiver missed-dose alerts enabled"
                    : "Caregiver alerts turned off", Toast.LENGTH_SHORT).show();
        });

        loadMedicalIdAndContact();
        fetchLocation();
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadMedicalIdAndContact();
    }

    private void loadMedicalIdAndContact() {
        currentUser = dbHelper.getUserRecord(userId);
        emergencyContact = currentUser != null ? currentUser.emergencyContact : null;

        if (currentUser != null) {
            tvMedIdPatient.setText("Patient: " + currentUser.name);
            tvMedIdBlood.setText("Blood: " + (TextUtils.isEmpty(currentUser.bloodGroup) ? "Not set" : currentUser.bloodGroup));
            tvMedIdAllergies.setText("Allergies: " + (TextUtils.isEmpty(currentUser.allergies) ? "None recorded" : currentUser.allergies));
            tvMedIdConditions.setText("Conditions: " + (TextUtils.isEmpty(currentUser.chronicConditions) ? "None recorded" : currentUser.chronicConditions));
            swCaregiverAlert.setChecked(currentUser.caregiverAlertsEnabled);
        }

        List<String> medNames = new ArrayList<>();
        for (DatabaseHelper.MedicineRecord m : dbHelper.getMedicineRecordsByUser(userId)) {
            medNames.add(m.medName + " (" + m.dosage + ")");
        }
        tvMedIdMeds.setText("Active Medicines: " + (medNames.isEmpty() ? "None" : TextUtils.join(", ", medNames)));

        if (TextUtils.isEmpty(emergencyContact)) {
            tvEmergencyContact.setText(R.string.emergency_no_contact);
            btnSendSms.setEnabled(false);
            btnCall.setEnabled(false);
        } else {
            tvEmergencyContact.setText(emergencyContact);
            btnSendSms.setEnabled(true);
            btnCall.setEnabled(true);
        }
    }

    private void fetchLocation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION},
                    LOCATION_PERMISSION_CODE);
            return;
        }

        boolean gpsEnabled = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER);
        boolean networkEnabled = locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER);

        if (gpsEnabled) locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 5000, 10, this);
        if (networkEnabled) locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000, 10, this);

        Location lastKnown = gpsEnabled ? locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER) : null;
        if (lastKnown == null && networkEnabled) {
            lastKnown = locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
        }
        if (lastKnown != null) {
            latitude = lastKnown.getLatitude();
            longitude = lastKnown.getLongitude();
            locationFetched = true;
            tvLocationInfo.setText(String.format(Locale.US, "Location: %.4f, %.4f", latitude, longitude));
            tvLocationInfo.setVisibility(TextView.VISIBLE);
        }
    }

    @Override
    public void onLocationChanged(@NonNull Location location) {
        latitude = location.getLatitude();
        longitude = location.getLongitude();
        locationFetched = true;
        tvLocationInfo.setText(String.format(Locale.US, "Location: %.4f, %.4f", latitude, longitude));
        tvLocationInfo.setVisibility(TextView.VISIBLE);
        locationManager.removeUpdates(this);
    }

    @Override
    public void onProviderEnabled(@NonNull String provider) {
    }

    @Override
    public void onProviderDisabled(@NonNull String provider) {
    }

    @Override
    public void onStatusChanged(String provider, int status, Bundle extras) {
    }

    private void handleSendSms() {
        if (TextUtils.isEmpty(emergencyContact)) {
            Toast.makeText(this, getString(R.string.emergency_no_contact), Toast.LENGTH_SHORT).show();
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.SEND_SMS}, SMS_PERMISSION_CODE);
            return;
        }
        sendSosMessage();
    }

    private void sendSosMessage() {
        try {
            StringBuilder msg = new StringBuilder("EMERGENCY SOS from MediTrack\n");
            if (currentUser != null) {
                msg.append("Patient: ").append(currentUser.name).append("\n");
                if (!TextUtils.isEmpty(currentUser.bloodGroup)) {
                    msg.append("Blood: ").append(currentUser.bloodGroup).append("\n");
                }
                if (!TextUtils.isEmpty(currentUser.allergies)) {
                    msg.append("Allergies: ").append(currentUser.allergies).append("\n");
                }
            }
            String currentTime = new SimpleDateFormat("hh:mm a", Locale.getDefault()).format(new Date());
            msg.append("Time: ").append(currentTime).append("\n");
            if (locationFetched) {
                msg.append("Location: https://maps.google.com/?q=").append(latitude).append(",").append(longitude);
            } else {
                msg.append("Location unavailable");
            }

            SmsManager smsManager = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    ? this.getSystemService(SmsManager.class)
                    : SmsManager.getDefault();

            if (smsManager != null) {
                ArrayList<String> parts = smsManager.divideMessage(msg.toString());
                smsManager.sendMultipartTextMessage(emergencyContact, null, parts, null, null);
                Toast.makeText(this, getString(R.string.sms_sent), Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "SMS service unavailable", Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.sms_failed), Toast.LENGTH_SHORT).show();
        }
    }

    private void handleCall() {
        if (TextUtils.isEmpty(emergencyContact)) {
            Toast.makeText(this, getString(R.string.emergency_no_contact), Toast.LENGTH_SHORT).show();
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.CALL_PHONE}, CALL_PERMISSION_CODE);
            return;
        }
        makePhoneCall();
    }

    private void makePhoneCall() {
        try {
            Intent callIntent = new Intent(Intent.ACTION_CALL);
            callIntent.setData(Uri.parse("tel:" + emergencyContact));
            startActivity(callIntent);
        } catch (SecurityException e) {
            Toast.makeText(this, "Call permission denied", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            switch (requestCode) {
                case SMS_PERMISSION_CODE:
                    sendSosMessage();
                    break;
                case CALL_PERMISSION_CODE:
                    makePhoneCall();
                    break;
                case LOCATION_PERMISSION_CODE:
                    fetchLocation();
                    break;
            }
        } else if (requestCode != CAREGIVER_SMS_CODE) {
            Toast.makeText(this, "Permission denied", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (locationManager != null) locationManager.removeUpdates(this);
    }
}
