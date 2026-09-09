package com.example.platform.ui.dialogs;

import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;

import androidx.annotation.NonNull;

import com.example.platform.R;
import com.google.android.material.chip.ChipGroup;

import java.util.HashMap;

public class DeviceDialog extends Dialog {

    private EditText seqNumberText;

    private Button btnSave;

    private ChipGroup deviceGroup;

    private int selected = 0;

    private final HashMap<Integer,String> seqNumberMap = new HashMap<>();

    //private final DeviceViewModel viewModel = DeviceViewModel.getInstance();

    public DeviceDialog(@NonNull Context context) {
        super(context, R.style.Theme_SettingsDialog);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.dialog_device);
        seqNumberText = findViewById(R.id.edit_text);
        deviceGroup = findViewById(R.id.device_group);
        btnSave = findViewById(R.id.save_button);


        btnSave.setOnClickListener(view -> {
            // 更新哈希表
            String seqNumber = seqNumberText.getText().toString();
            seqNumberMap.put(selected,seqNumber);
        });

        deviceGroup.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (checkedIds.isEmpty())
                return;
            int curId = checkedIds.get(0);
            if (curId == R.id.device_1){
                selected = 0;
                //viewModel.setName(EcgConfig.DEVICE_NAME_PREFIX + seqNumberMap.getOrDefault(0,"000"));
            }
            else if (curId == R.id.device_2) {
                selected = 1;
                //viewModel.setName(EcgConfig.DEVICE_NAME_PREFIX + seqNumberMap.getOrDefault(1,"000"));
            }
            else if (curId == R.id.device_3){
                selected = 2;
                //viewModel.setName(EcgConfig.DEVICE_NAME_PREFIX + seqNumberMap.getOrDefault(2,"000"));
            }
            else if (curId == R.id.device_4){
                selected = 3;
                //viewModel.setName(EcgConfig.DEVICE_NAME_PREFIX + seqNumberMap.getOrDefault(3,"000"));
            }
            //seqNumberText.setText(viewModel.getName());
        });

        Button btnClose = findViewById(R.id.btn_close);
        btnClose.setOnClickListener(view -> {
            dismiss();
        });
    }
}
