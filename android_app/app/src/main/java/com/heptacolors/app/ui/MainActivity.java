package com.heptacolors.app.ui;

import android.content.Intent;
import android.os.Bundle;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import com.heptacolors.app.R;
import com.heptacolors.app.game.FullScreenGameView;

public class MainActivity extends BaseActivity {
    private Spinner spinnerZenSides;
    private TextView tvRoomStatus;
    private EditText etRoomCode;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        bindNavbar(R.id.navPlay);

        spinnerZenSides = findViewById(R.id.spinnerZenSides);
        tvRoomStatus = findViewById(R.id.tvRoomStatus);
        etRoomCode = findViewById(R.id.etRoomCode);

        String[] sides = {"3", "4", "5", "6", "7", "8", "9"};
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, sides);
        spinnerZenSides.setAdapter(adapter);
        spinnerZenSides.setSelection(6); // Default 9 (Nonagon), matching game.html

        Button btnStartZen = findViewById(R.id.btnStartZen);
        btnStartZen.setOnClickListener(v -> {
            int chosen = Integer.parseInt((String) spinnerZenSides.getSelectedItem());
            launchGame(FullScreenGameView.MODE_ZEN, chosen, 0, null);
        });

        findViewById(R.id.btnArcade1).setOnClickListener(v -> launchGame(FullScreenGameView.MODE_ARCADE, 7, 1, null));
        findViewById(R.id.btnArcade2).setOnClickListener(v -> launchGame(FullScreenGameView.MODE_ARCADE, 5, 2, null));
        findViewById(R.id.btnArcade3).setOnClickListener(v -> launchGame(FullScreenGameView.MODE_ARCADE, 3, 3, null));

        findViewById(R.id.btnCreateRoom).setOnClickListener(v -> {
            clearFocusAndHideKeyboard();
            tvRoomStatus.setText("Creating online room...");
            launchGame(FullScreenGameView.MODE_COMPETITIVE_ONLINE, 7, 0, "");
        });

        findViewById(R.id.btnJoinRoom).setOnClickListener(v -> {
            clearFocusAndHideKeyboard();
            String code = etRoomCode.getText().toString().replaceAll("\\D+", "");
            if (code.length() != 6) {
                tvRoomStatus.setText("Enter a valid 6-digit room code.");
                return;
            }
            tvRoomStatus.setText("Joining room " + code + "...");
            launchGame(FullScreenGameView.MODE_COMPETITIVE_ONLINE, 7, 0, code);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncAuthUi();
    }

    private void launchGame(String mode, int sides, int arcadeLevel, String roomCode) {
        clearFocusAndHideKeyboard();
        Intent intent = new Intent(this, GameActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        intent.putExtra(GameActivity.EXTRA_MODE, mode);
        intent.putExtra(GameActivity.EXTRA_SIDES, sides);
        intent.putExtra(GameActivity.EXTRA_ARCADE_LEVEL, arcadeLevel);
        if (roomCode != null) intent.putExtra(GameActivity.EXTRA_ROOM_CODE, roomCode);
        startActivity(intent);
        disableTransition();
    }
}
