package com.heptacolors.app.ui;

import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import com.heptacolors.app.R;
import com.heptacolors.app.model.UserSession;
import com.heptacolors.app.network.ApiClient;

/**
 * Dedicated Sign In / Register screen opened from the top navbar Sign In button.
 * Once authenticated, the top navbar button automatically switches to red Logout.
 */
public class AuthActivity extends BaseActivity {
    private TextView tvStatus;
    private Button btnModeSignIn;
    private Button btnModeRegister;
    private Button btnSubmit;
    private EditText etName;
    private EditText etEmail;
    private EditText etPassword;
    private EditText etConfirmPassword;

    private ApiClient api;
    private boolean registerMode = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_auth);
        bindNavbar(R.id.btnAuth);

        api = new ApiClient(session);

        tvStatus = findViewById(R.id.tvAuthStatus);
        btnModeSignIn = findViewById(R.id.btnModeSignIn);
        btnModeRegister = findViewById(R.id.btnModeRegister);
        btnSubmit = findViewById(R.id.btnAuthSubmit);
        etName = findViewById(R.id.etAuthName);
        etEmail = findViewById(R.id.etAuthEmail);
        etPassword = findViewById(R.id.etAuthPassword);
        etConfirmPassword = findViewById(R.id.etAuthConfirmPassword);

        btnModeSignIn.setOnClickListener(v -> setMode(false));
        btnModeRegister.setOnClickListener(v -> setMode(true));
        btnSubmit.setOnClickListener(v -> submitAuth());

        setMode(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncAuthUi();
        UserSession active = session.getSession();
        if (active != null) {
            navigateTo(ProfileActivity.class);
        }
    }

    private void setMode(boolean isRegister) {
        registerMode = isRegister;
        etName.setVisibility(isRegister ? View.VISIBLE : View.GONE);
        etConfirmPassword.setVisibility(isRegister ? View.VISIBLE : View.GONE);
        btnSubmit.setText(isRegister ? "Create Account" : "Sign In");

        btnModeSignIn.setBackgroundResource(isRegister ? R.drawable.bg_btn : R.drawable.bg_btn_emerald);
        btnModeSignIn.setTextColor(isRegister ? Color.WHITE : Color.parseColor("#FF052E16"));

        btnModeRegister.setBackgroundResource(isRegister ? R.drawable.bg_btn_emerald : R.drawable.bg_btn);
        btnModeRegister.setTextColor(isRegister ? Color.parseColor("#FF052E16") : Color.WHITE);
    }

    private void submitAuth() {
        String name = etName.getText().toString().trim();
        String email = etEmail.getText().toString().trim();
        String password = etPassword.getText().toString();
        String confirm = etConfirmPassword.getText().toString();

        if (email.isEmpty() || password.isEmpty()) {
            tvStatus.setText("Please enter your email and password.");
            return;
        }
        if (password.length() < 6) {
            tvStatus.setText("Password must be at least 6 characters.");
            return;
        }
        if (registerMode) {
            if (name.isEmpty()) {
                tvStatus.setText("Please enter a username.");
                return;
            }
            if (!password.equals(confirm)) {
                tvStatus.setText("Passwords do not match.");
                return;
            }
        }

        clearFocusAndHideKeyboard();
        tvStatus.setText(registerMode ? "Creating account..." : "Signing in...");
        btnSubmit.setEnabled(false);

        new Thread(() -> {
            try {
                UserSession u = registerMode
                        ? api.register(name, email, password)
                        : api.login(email, password);
                session.saveSession(u.userId, u.name, u.email, u.token);
                runOnUiThread(() -> {
                    btnSubmit.setEnabled(true);
                    syncAuthUi();
                    navigateTo(MainActivity.class);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    btnSubmit.setEnabled(true);
                    tvStatus.setText("Auth error: " + e.getMessage());
                });
            }
        }).start();
    }
}
