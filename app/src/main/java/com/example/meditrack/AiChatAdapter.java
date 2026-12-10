package com.example.meditrack;

import android.content.Context;
import android.net.Uri;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.example.meditrack.util.MarkdownFormatter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * ListView adapter displaying conversational turns between the patient and the MediTrack AI Talking Agent.
 */
public class AiChatAdapter extends BaseAdapter {

    public static class ChatMessage {
        public final boolean isUser;
        public String text;
        public boolean isCloudAi;
        public final List<Uri> imageUris;
        public boolean isStreaming;

        public ChatMessage(boolean isUser, String text, boolean isCloudAi) {
            this(isUser, text, isCloudAi, (List<Uri>) null, false);
        }

        public ChatMessage(boolean isUser, String text, boolean isCloudAi, Uri imageUri, boolean isStreaming) {
            this(isUser, text, isCloudAi,
                    imageUri != null ? Collections.singletonList(imageUri) : Collections.emptyList(),
                    isStreaming);
        }

        public ChatMessage(boolean isUser, String text, boolean isCloudAi, List<Uri> imageUris, boolean isStreaming) {
            this.isUser = isUser;
            this.text = text != null ? text : "";
            this.isCloudAi = isCloudAi;
            this.imageUris = imageUris != null
                    ? Collections.unmodifiableList(new ArrayList<>(imageUris))
                    : Collections.emptyList();
            this.isStreaming = isStreaming;
        }
    }

    public interface OnSpeakClickListener {
        void onSpeakClick(String text);
    }

    public interface OnImageClickListener {
        void onImageClick(Uri imageUri);
    }

    private final List<ChatMessage> messages;
    private final LayoutInflater inflater;
    private final Context context;
    private OnSpeakClickListener speakListener;
    private OnImageClickListener imageClickListener;

    public AiChatAdapter(Context context, List<ChatMessage> messages) {
        this.context = context;
        this.messages = messages;
        this.inflater = LayoutInflater.from(context);
    }

    public void setOnSpeakClickListener(OnSpeakClickListener listener) {
        this.speakListener = listener;
    }

    public void setOnImageClickListener(OnImageClickListener listener) {
        this.imageClickListener = listener;
    }

    @Override
    public int getCount() {
        return messages.size();
    }

    @Override
    public ChatMessage getItem(int position) {
        return messages.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ViewHolder holder;
        if (convertView == null) {
            convertView = inflater.inflate(R.layout.item_ai_message, parent, false);
            holder = new ViewHolder();
            holder.userContainer = convertView.findViewById(R.id.ll_user_bubble_container);
            holder.botContainer = convertView.findViewById(R.id.ll_bot_bubble_container);
            holder.hsvUserAttachedImages = convertView.findViewById(R.id.hsv_user_attached_images);
            holder.llUserAttachedImages = convertView.findViewById(R.id.ll_user_attached_images);
            holder.tvUserMessage = convertView.findViewById(R.id.tv_user_message);
            holder.tvBotMessage = convertView.findViewById(R.id.tv_bot_message);
            holder.tvBotSource = convertView.findViewById(R.id.tv_bot_source_label);
            holder.btnSpeak = convertView.findViewById(R.id.btn_msg_speak);
            convertView.setTag(holder);
        } else {
            holder = (ViewHolder) convertView.getTag();
        }

        ChatMessage msg = getItem(position);
        if (msg.isUser) {
            holder.userContainer.setVisibility(View.VISIBLE);
            holder.botContainer.setVisibility(View.GONE);
            bindUserImages(holder, msg.imageUris);
            if (!msg.text.isEmpty()) {
                holder.tvUserMessage.setVisibility(View.VISIBLE);
                holder.tvUserMessage.setText(msg.text);
            } else {
                holder.tvUserMessage.setVisibility(View.GONE);
            }
        } else {
            clearUserImages(holder);
            holder.userContainer.setVisibility(View.GONE);
            holder.botContainer.setVisibility(View.VISIBLE);
            holder.tvBotMessage.setText(MarkdownFormatter.format(msg.text));
            holder.tvBotSource.setText("MediTrack AI");
            if (msg.isStreaming) {
                holder.btnSpeak.setText("Streaming…");
                holder.btnSpeak.setEnabled(false);
                holder.btnSpeak.setOnClickListener(null);
            } else {
                holder.btnSpeak.setText(R.string.ai_speak_listen);
                holder.btnSpeak.setEnabled(true);
                holder.btnSpeak.setOnClickListener(v -> {
                    if (speakListener != null) {
                        speakListener.onSpeakClick(msg.text);
                    }
                });
            }
        }
        return convertView;
    }

    public boolean updateVisibleBotMessageText(android.widget.ListView listView, int position, String rawText) {
        if (listView == null || position < 0 || position >= messages.size()) return false;
        int first = listView.getFirstVisiblePosition();
        int last = listView.getLastVisiblePosition();
        if (position < first || position > last) {
            return false;
        }
        View child = listView.getChildAt(position - first);
        if (child == null) return false;
        Object tag = child.getTag();
        if (tag instanceof ViewHolder) {
            ViewHolder holder = (ViewHolder) tag;
            holder.tvBotMessage.setText(MarkdownFormatter.format(rawText));
            return true;
        }
        return false;
    }

    private void clearUserImages(ViewHolder holder) {
        if (holder.boundImageUris != null && holder.boundImageUris.isEmpty()) {
            return;
        }
        holder.boundImageUris = Collections.emptyList();
        if (holder.hsvUserAttachedImages != null) {
            holder.hsvUserAttachedImages.setVisibility(View.GONE);
        }
        if (holder.llUserAttachedImages != null) {
            holder.llUserAttachedImages.removeAllViews();
        }
    }

    private void bindUserImages(ViewHolder holder, List<Uri> imageUris) {
        if (imageUris == null || imageUris.isEmpty()) {
            clearUserImages(holder);
            return;
        }
        holder.hsvUserAttachedImages.setVisibility(View.VISIBLE);
        if (imageUris.equals(holder.boundImageUris)) {
            return;
        }
        holder.boundImageUris = new ArrayList<>(imageUris);
        holder.llUserAttachedImages.removeAllViews();

        float density = context.getResources().getDisplayMetrics().density;
        boolean single = imageUris.size() == 1;
        int widthPx = Math.round((single ? 180 : 118) * density);
        int heightPx = Math.round((single ? 136 : 104) * density);
        int gapPx = Math.round(6 * density);
        int padPx = Math.round(2 * density);

        for (int i = 0; i < imageUris.size(); i++) {
            Uri uri = imageUris.get(i);
            ImageView iv = new ImageView(context);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(widthPx, heightPx);
            if (i < imageUris.size() - 1) {
                lp.setMarginEnd(gapPx);
            }
            iv.setLayoutParams(lp);
            iv.setBackgroundResource(R.drawable.bg_card);
            iv.setPadding(padPx, padPx, padPx, padPx);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setContentDescription("Uploaded health image " + (i + 1));
            iv.setImageURI(uri);
            iv.setOnClickListener(v -> {
                if (imageClickListener != null) {
                    imageClickListener.onImageClick(uri);
                }
            });
            holder.llUserAttachedImages.addView(iv);
        }
    }

    private static class ViewHolder {
        LinearLayout userContainer;
        LinearLayout botContainer;
        HorizontalScrollView hsvUserAttachedImages;
        LinearLayout llUserAttachedImages;
        List<Uri> boundImageUris = Collections.emptyList();
        TextView tvUserMessage;
        TextView tvBotMessage;
        TextView tvBotSource;
        TextView btnSpeak;
    }
}