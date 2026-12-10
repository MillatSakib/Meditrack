package com.example.meditrack;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.example.meditrack.util.NavigationHelper;
import com.google.android.material.button.MaterialButton;

/**
 * Uses LocationManager to fetch GPS coordinates and opens Google Maps
 * to find nearby pharmacies via implicit intent.
 */
public class NearbyPharmacyActivity extends AppCompatActivity implements LocationListener {

    private static final int LOCATION_PERMISSION_CODE = 100;

    private TextView tvLocationStatus, tvCoordinates;
    private MaterialButton btnOpenMaps;
    private LocationManager locationManager;

    private double latitude = 0.0;
    private double longitude = 0.0;
    private boolean locationFound = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_nearby_pharmacy);
        NavigationHelper.setupBackAndMenu(this);

        tvLocationStatus = findViewById(R.id.tv_location_status);
        tvCoordinates = findViewById(R.id.tv_coordinates);
        btnOpenMaps = findViewById(R.id.btn_open_maps);

        locationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);

        btnOpenMaps.setOnClickListener(v -> openGoogleMaps());

        checkAndRequestPermission();
    }

    private void checkAndRequestPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                    },
                    LOCATION_PERMISSION_CODE);
        } else {
            fetchLocation();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == LOCATION_PERMISSION_CODE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                fetchLocation();
            } else {
                tvLocationStatus.setText(R.string.location_error);
                Toast.makeText(this, "Location permission denied", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void fetchLocation() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        tvLocationStatus.setText(R.string.location_fetching);

        // Try GPS provider first
        boolean gpsEnabled = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER);
        boolean networkEnabled = locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER);

        if (gpsEnabled) {
            locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    5000, 10, this);
        }

        if (networkEnabled) {
            locationManager.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    5000, 10, this);
        }

        if (!gpsEnabled && !networkEnabled) {
            tvLocationStatus.setText(R.string.location_error);
            return;
        }

        // Try to get last known location as fallback
        Location lastKnown = null;
        if (gpsEnabled) {
            lastKnown = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
        }
        if (lastKnown == null && networkEnabled) {
            lastKnown = locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
        }

        if (lastKnown != null) {
            updateLocationUI(lastKnown);
        }
    }

    @Override
    public void onLocationChanged(@NonNull Location location) {
        updateLocationUI(location);
        // Stop updates after first fix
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

    private void updateLocationUI(Location location) {
        latitude = location.getLatitude();
        longitude = location.getLongitude();
        locationFound = true;

        tvLocationStatus.setText("Location found!");
        
        // Fetch exact address using Geocoder
        android.location.Geocoder geocoder = new android.location.Geocoder(this, java.util.Locale.getDefault());
        String addressText = "";
        try {
            java.util.List<android.location.Address> addresses = geocoder.getFromLocation(latitude, longitude, 1);
            if (addresses != null && !addresses.isEmpty()) {
                addressText = addresses.get(0).getAddressLine(0);
            } else {
                addressText = String.format(java.util.Locale.getDefault(), "%.4f, %.4f", latitude, longitude);
            }
        } catch (Exception e) {
            addressText = String.format(java.util.Locale.getDefault(), "%.4f, %.4f", latitude, longitude);
        }

        // Get exact time
        java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("hh:mm a, dd MMM yyyy", java.util.Locale.getDefault());
        String currentTime = sdf.format(new java.util.Date());

        tvCoordinates.setText("Time: " + currentTime + "\nLocation: " + addressText);

        tvCoordinates.setVisibility(View.VISIBLE);
        btnOpenMaps.setEnabled(true);
    }

    private void openGoogleMaps() {
        if (!locationFound) {
            Toast.makeText(this, "Location not available yet", Toast.LENGTH_SHORT).show();
            return;
        }

        // Open Google Maps with pharmacy search near current location
        String uri = String.format("geo:%f,%f?q=pharmacy", latitude, longitude);
        Intent mapIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
        mapIntent.setPackage("com.google.android.apps.maps");

        if (mapIntent.resolveActivity(getPackageManager()) != null) {
            startActivity(mapIntent);
        } else {
            // Fallback: open in browser
            String browserUri = String.format(
                    "https://www.google.com/maps/search/pharmacy/@%f,%f,15z",
                    latitude, longitude);
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(browserUri)));
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (locationManager != null) {
            locationManager.removeUpdates(this);
        }
    }
}
