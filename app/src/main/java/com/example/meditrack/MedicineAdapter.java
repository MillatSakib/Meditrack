package com.example.meditrack;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import java.util.List;

/**
 * Custom ListView adapter for displaying medicine items on the dashboard,
 * including meal timing tags, refill soon warnings, status toggle, edit, and delete.
 */
public class MedicineAdapter extends BaseAdapter {

    private final Context context;
    private List<String[]> medicines;
    private final LayoutInflater inflater;
    private OnMedicineClickListener listener;

    public interface OnMedicineClickListener {
        void onMedicineClick(int medId, String medName, String currentStatus);
        void onMedicineEdit(int medId);
        void onMedicineDelete(int medId, String medName);
    }

    /**
     * @param medicines each String[] = {id, name, dosage, timing, frequency, daysLeft, status, mealTiming}
     */
    public MedicineAdapter(Context context, List<String[]> medicines) {
        this.context = context;
        this.medicines = medicines;
        this.inflater = LayoutInflater.from(context);
    }

    public void setOnMedicineClickListener(OnMedicineClickListener listener) {
        this.listener = listener;
    }

    public void updateData(List<String[]> newMedicines) {
        this.medicines = newMedicines;
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return medicines != null ? medicines.size() : 0;
    }

    @Override
    public String[] getItem(int position) {
        return medicines.get(position);
    }

    @Override
    public long getItemId(int position) {
        try {
            return Long.parseLong(medicines.get(position)[0]);
        } catch (NumberFormatException e) {
            return position;
        }
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ViewHolder holder;

        if (convertView == null) {
            convertView = inflater.inflate(R.layout.item_medicine, parent, false);
            holder = new ViewHolder();
            holder.tvMedName = convertView.findViewById(R.id.tv_med_name);
            holder.tvMedDosage = convertView.findViewById(R.id.tv_med_dosage);
            holder.tvMedTiming = convertView.findViewById(R.id.tv_med_timing);
            holder.tvRefillBadge = convertView.findViewById(R.id.tv_refill_badge);
            holder.tvStatus = convertView.findViewById(R.id.tv_status);
            holder.btnEdit = convertView.findViewById(R.id.btn_edit_med);
            holder.btnDelete = convertView.findViewById(R.id.btn_delete_med);
            convertView.setTag(holder);
        } else {
            holder = (ViewHolder) convertView.getTag();
        }

        String[] med = getItem(position);
        String mealTag = (med.length > 7 && med[7] != null && !med[7].isEmpty()) ? med[7] : "Anytime";

        holder.tvMedName.setText(med[1]);
        holder.tvMedDosage.setText(med[2] + "  •  " + med[4] + "  •  " + mealTag);
        holder.tvMedTiming.setText(med[3] + "  •  " + med[5] + " days left");

        // Refill Soon indicator when daysLeft <= 2
        int daysLeft = 0;
        try {
            daysLeft = Integer.parseInt(med[5]);
        } catch (NumberFormatException ignored) {
        }
        if (daysLeft <= 2) {
            holder.tvRefillBadge.setVisibility(View.VISIBLE);
            holder.tvRefillBadge.setText(daysLeft == 0
                    ? "Refill required"
                    : "Refill soon (" + daysLeft + " day left)");
        } else {
            holder.tvRefillBadge.setVisibility(View.GONE);
        }

        String status = med[6];
        holder.tvStatus.setText(status);

        if ("Taken".equalsIgnoreCase(status)) {
            holder.tvStatus.setBackgroundResource(R.drawable.bg_status_taken);
            holder.tvStatus.setTextColor(ContextCompat.getColor(context, R.color.badgeTakenText));
        } else {
            holder.tvStatus.setBackgroundResource(R.drawable.bg_status_pending);
            holder.tvStatus.setTextColor(ContextCompat.getColor(context, R.color.badgePendingText));
        }

        final int medId;
        try {
            medId = Integer.parseInt(med[0]);
        } catch (NumberFormatException e) {
            return convertView;
        }
        final String medName = med[1];
        final String currentStatus = status;

        convertView.setOnClickListener(v -> {
            if (listener != null) listener.onMedicineClick(medId, medName, currentStatus);
        });

        holder.btnEdit.setOnClickListener(v -> {
            if (listener != null) listener.onMedicineEdit(medId);
        });

        holder.btnDelete.setOnClickListener(v -> {
            if (listener != null) listener.onMedicineDelete(medId, medName);
        });

        return convertView;
    }

    private static class ViewHolder {
        TextView tvMedName;
        TextView tvMedDosage;
        TextView tvMedTiming;
        TextView tvRefillBadge;
        TextView tvStatus;
        ImageView btnEdit;
        ImageView btnDelete;
    }
}
