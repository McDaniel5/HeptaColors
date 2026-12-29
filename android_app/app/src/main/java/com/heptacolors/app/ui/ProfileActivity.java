package com.heptacolors.app.ui;

import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;

import com.heptacolors.app.R;
import com.heptacolors.app.data.ScoreRepository;
import com.heptacolors.app.model.UserSession;
import com.heptacolors.app.network.ApiClient;

/**
 * Profile management matching game_files/profile/profile.js and backends/routes/authRoutes.js:
 * PUT /api/auth/profile requires currentPassword and accepts optional name, email, and/or newPassword.
 */
public class ProfileActivity extends BaseActivity {
    private TextView tvStatus;
    private View cardOnlineProfile;
    private EditText etCurrentPassword;
    private EditText etProfileName;
    private EditText etProfileEmail;
    private EditText etNewPassword;
    private EditText etConfirmNewPassword;
    private Button btnUpdateProfile;

    private EditText etServerUrl;
    private CheckBox cbTrustCert;

    private ScoreRepository repo;
    private ApiClient api;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_profile);
        bindNavbar(R.id.navProfile);

        repo = new ScoreRepository(this);
        api = new ApiClient(session);

        tvStatus = findViewById(R.id.tvProfileStatus);
        cardOnlineProfile = findViewById(R.id.cardOnlineProfile);
        etCurrentPassword = findViewById(R.id.etCurrentPassword);
        etProfileName = findViewById(R.id.etProfileName);
        etProfileEmail = findViewById(R.id.etProfileEmail);
        etNewPassword = findViewById(R.id.etNewPassword);
        etConfirmNewPassword = findViewById(R.id.etConfirmNewPassword);
        btnUpdateProfile = findViewById(R.id.btnUpdateProfile);

        etServerUrl = findViewById(R.id.etServerUrl);
        cbTrustCert = findViewById(R.id.cbTrustDevCert);

        btnUpdateProfile.setOnClickListener(v -> submitOnlineProfileUpdate());

        findViewById(R.id.btnSaveSettings).setOnClickListener(v -> {
            clearFocusAndHideKeyboard();
            session.setServerUrl(etServerUrl.getText().toString());
            session.setTrustDevCert(cbTrustCert.isChecked());
            tvStatus.setText("Server settings saved.");
        });

        findViewById(R.id.btnSyncScores).setOnClickListener(v -> {
            clearFocusAndHideKeyboard();
            tvStatus.setText("Syncing offline Android scores...");
            new Thread(() -> {
                int count = repo.syncPendingScores();
                runOnUiThread(() -> tvStatus.setText("Synced " + count + " offline Android score(s) to server."));
            }).start();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncAuthUi();
        populateFields();
    }

    @Override
    protected void onAuthChanged() {
        populateFields();
    }

    private void populateFields() {
        UserSession active = session.getSession();
        etServerUrl.setText(session.getServerUrl());
        cbTrustCert.setChecked(session.isTrustDevCert());

        if (active != null) {
            cardOnlineProfile.setVisibility(View.VISIBLE);
            tvStatus.setText("Signed in as " + active.name + " #" + active.userId + " (" + active.email + ")");
        } else {
            cardOnlineProfile.setVisibility(View.GONE);
            tvStatus.setText("Not signed in. Tap Sign In in the top bar to log in or register.");
        }
    }

    private void submitOnlineProfileUpdate() {
        UserSession active = session.getSession();
        if (active == null || !active.isOnlineAuthenticated()) {
            tvStatus.setText("Not signed in. Tap Sign In first.");
            return;
        }

        String currentPassword = etCurrentPassword.getText().toString();
        String newName = etProfileName.getText().toString().trim();
        String newEmail = etProfileEmail.getText().toString().trim();
        String newPassword = etNewPassword.getText().toString();
        String confirmPassword = etConfirmNewPassword.getText().toString();

        if (currentPassword.isEmpty()) {
            tvStatus.setText("Current password is required to make changes.");
            return;
        }
        if (newName.isEmpty() && newEmail.isEmpty() && newPassword.isEmpty()) {
            tvStatus.setText("Enter a new nickname, email, or password to update.");
            return;
        }
        if (!newPassword.isEmpty()) {
            if (newPassword.length() < 6) {
                tvStatus.setText("New password must be at least 6 characters long.");
                return;
            }
            if (!newPassword.equals(confirmPassword)) {
                tvStatus.setText("New passwords do not match.");
                return;
            }
        }

        clearFocusAndHideKeyboard();
        tvStatus.setText("Updating profile...");
        btnUpdateProfile.setEnabled(false);

        new Thread(() -> {
            try {
                UserSession updated = api.updateProfile(currentPassword, newName, newEmail, newPassword);
                session.saveSession(updated.userId, updated.name, updated.email, updated.token);
                runOnUiThread(() -> {
                    btnUpdateProfile.setEnabled(true);
                    etCurrentPassword.setText("");
                    etProfileName.setText("");
                    etProfileEmail.setText("");
                    etNewPassword.setText("");
                    etConfirmNewPassword.setText("");
                    syncAuthUi();
                    tvStatus.setText("Profile updated. Signed in as " + updated.name + " #" + updated.userId + " (" + updated.email + ")");
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    btnUpdateProfile.setEnabled(true);
                    tvStatus.setText("Update error: " + e.getMessage());
                });
            }
        }).start();
    }
}
