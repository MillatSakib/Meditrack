package com.example.meditrack;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.util.LruCache;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Filter;
import android.widget.Filterable;
import android.widget.ImageView;
import android.widget.TextView;

import com.example.meditrack.cloud.ImageEncodingHelper;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Custom adapter for prescription ListView with search/filter capability
 * and offline + cloud-synced image support.
 */
public class PrescriptionAdapter extends BaseAdapter implements Filterable {

    public interface OnPrescriptionDeleteListener {
        void onDeleteClick(int rxId);
    }

    private final Context context;
    private List<String[]> prescriptions;
    private List<String[]> prescriptionsFull;
    private final LayoutInflater inflater;
    private PrescriptionFilter filter;
    private OnPrescriptionDeleteListener deleteListener;
    private final LruCache<String, Bitmap> bitmapCache = new LruCache<>(16);

    /**
     * @param context       Activity context
     * @param prescriptions List of prescriptions; each String[] = {id, doctor, diagnosis, date, details, imageUri, imageBase64}
     */
    public PrescriptionAdapter(Context context, List<String[]> prescriptions) {
        this.context = context;
        this.prescriptions = new ArrayList<>(prescriptions);
        this.prescriptionsFull = new ArrayList<>(prescriptions);
        this.inflater = LayoutInflater.from(context);
    }

    public void setOnPrescriptionDeleteListener(OnPrescriptionDeleteListener listener) {
        this.deleteListener = listener;
    }

    public void updateData(List<String[]> newPrescriptions) {
        this.prescriptions = new ArrayList<>(newPrescriptions);
        this.prescriptionsFull = new ArrayList<>(newPrescriptions);
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return prescriptions != null ? prescriptions.size() : 0;
    }

    @Override
    public String[] getItem(int position) {
        return prescriptions.get(position);
    }

    @Override
    public long getItemId(int position) {
        try {
            return Long.parseLong(prescriptions.get(position)[0]);
        } catch (NumberFormatException e) {
            return position;
        }
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ViewHolder holder;

        if (convertView == null) {
            convertView = inflater.inflate(R.layout.item_prescription, parent, false);
            holder = new ViewHolder();
            holder.tvDoctorName = convertView.findViewById(R.id.tv_doctor_name);
            holder.tvDiagnosis = convertView.findViewById(R.id.tv_diagnosis);
            holder.tvDate = convertView.findViewById(R.id.tv_rx_date);
            holder.tvDetails = convertView.findViewById(R.id.tv_rx_details);
            holder.ivImage = convertView.findViewById(R.id.iv_rx_image);
            holder.btnDelete = convertView.findViewById(R.id.btn_delete_rx);
            convertView.setTag(holder);
        } else {
            holder = (ViewHolder) convertView.getTag();
        }

        String[] rx = getItem(position);

        holder.tvDoctorName.setText("Dr. " + rx[1]);
        holder.tvDiagnosis.setText("Diagnosis: " + rx[2]);
        holder.tvDate.setText(rx[3]);
        holder.tvDetails.setText(rx[4]);

        bindPrescriptionImage(holder.ivImage, rx);

        holder.btnDelete.setOnClickListener(v -> {
            if (deleteListener != null) {
                try {
                    int id = Integer.parseInt(rx[0]);
                    deleteListener.onDeleteClick(id);
                } catch (NumberFormatException ignored) {
                }
            }
        });

        return convertView;
    }

    private void bindPrescriptionImage(ImageView imageView, String[] rx) {
        String imageUri = rx.length > 5 ? rx[5] : null;
        String imageBase64 = rx.length > 6 ? rx[6] : null;

        if (imageUri != null && !imageUri.isEmpty() && isUriReadable(imageUri)) {
            try {
                imageView.setImageURI(null);
                imageView.setImageURI(Uri.parse(imageUri));
                imageView.setVisibility(View.VISIBLE);
                return;
            } catch (Exception ignored) {
            }
        }

        if (imageBase64 != null && !imageBase64.isEmpty()) {
            String cacheKey = rx[0];
            Bitmap cached = bitmapCache.get(cacheKey);
            if (cached == null) {
                cached = ImageEncodingHelper.decodeBase64ToBitmap(imageBase64);
                if (cached != null) {
                    bitmapCache.put(cacheKey, cached);
                }
            }
            if (cached != null) {
                imageView.setImageBitmap(cached);
                imageView.setVisibility(View.VISIBLE);
                return;
            }
        }

        imageView.setVisibility(View.GONE);
    }

    private boolean isUriReadable(String uriStr) {
        try {
            Uri uri = Uri.parse(uriStr);
            if ("file".equals(uri.getScheme())) {
                return uri.getPath() != null && new File(uri.getPath()).exists();
            }
            try (InputStream is = context.getContentResolver().openInputStream(uri)) {
                return is != null;
            }
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public Filter getFilter() {
        if (filter == null) {
            filter = new PrescriptionFilter();
        }
        return filter;
    }

    private static class ViewHolder {
        TextView tvDoctorName;
        TextView tvDiagnosis;
        TextView tvDate;
        TextView tvDetails;
        ImageView ivImage;
        ImageView btnDelete;
    }

    private class PrescriptionFilter extends Filter {
        @Override
        protected FilterResults performFiltering(CharSequence constraint) {
            FilterResults results = new FilterResults();

            if (constraint == null || constraint.length() == 0) {
                results.values = new ArrayList<>(prescriptionsFull);
                results.count = prescriptionsFull.size();
            } else {
                String filterPattern = constraint.toString().toLowerCase().trim();
                List<String[]> filteredList = new ArrayList<>();

                for (String[] rx : prescriptionsFull) {
                    String doctor = rx[1] != null ? rx[1].toLowerCase() : "";
                    String diagnosis = rx[2] != null ? rx[2].toLowerCase() : "";
                    String details = rx[4] != null ? rx[4].toLowerCase() : "";

                    if (doctor.contains(filterPattern) ||
                            diagnosis.contains(filterPattern) ||
                            details.contains(filterPattern)) {
                        filteredList.add(rx);
                    }
                }

                results.values = filteredList;
                results.count = filteredList.size();
            }
            return results;
        }

        @Override
        @SuppressWarnings("unchecked")
        protected void publishResults(CharSequence constraint, FilterResults results) {
            prescriptions = (List<String[]>) results.values;
            if (results.count > 0) {
                notifyDataSetChanged();
            } else {
                notifyDataSetInvalidated();
            }
        }
    }
}
