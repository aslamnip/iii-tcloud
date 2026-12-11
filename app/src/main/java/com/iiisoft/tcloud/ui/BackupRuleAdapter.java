package com.iiisoft.tcloud.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.iiisoft.tcloud.R;
import com.iiisoft.tcloud.db.TCloudDb;

import java.util.List;

public class BackupRuleAdapter extends RecyclerView.Adapter<BackupRuleAdapter.VH> {
    public interface OnRemoveListener {
        void onRemove(TCloudDb.BackupRuleRow rule);
    }

    private final List<TCloudDb.BackupRuleRow> rules;
    private final OnRemoveListener listener;

    public BackupRuleAdapter(List<TCloudDb.BackupRuleRow> rules, OnRemoveListener listener) {
        this.rules = rules;
        this.listener = listener;
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_backup_rule, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int pos) {
        TCloudDb.BackupRuleRow r = rules.get(pos);
        h.local.setText("Phone: " + r.localName);
        h.target.setText("➔ Cloud: " + r.targetFolderName);
        h.btnRemove.setOnClickListener(v -> listener.onRemove(r));
    }

    @Override
    public int getItemCount() {
        return rules.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final TextView local, target, btnRemove;

        VH(@NonNull View v) {
            super(v);
            local = v.findViewById(R.id.tv_rule_local);
            target = v.findViewById(R.id.tv_rule_target);
            btnRemove = v.findViewById(R.id.btn_remove_rule);
        }
    }
}
