package com.heptacolors.app.ui;

import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.core.widget.ImageViewCompat;

import com.heptacolors.app.R;
import com.heptacolors.app.data.SessionManager;

/**
 * Shared dual navigation chrome with Android 15 edge-to-edge WindowInsets,
 * IME keyboard scrolling support, and zero-animation page switches.
 */
public abstract class BaseActivity extends AppCompatActivity {
    protected SessionManager session;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        session = new SessionManager(this);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (controller != null) {
            controller.setAppearanceLightStatusBars(false);
            controller.setAppearanceLightNavigationBars(false);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        clearFocusAndHideKeyboard();
    }

    protected void clearFocusAndHideKeyboard() {
        View root = findViewById(android.R.id.content);
        if (root != null) {
            View focused = getCurrentFocus();
            if (focused != null) {
                focused.clearFocus();
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.hideSoftInputFromWindow(focused.getWindowToken(), 0);
                }
            }
            root.setFocusableInTouchMode(true);
            root.requestFocus();
        }
    }

    protected void bindNavbar(int activeNavId) {
        final View root = findViewById(android.R.id.content);
        final View topNavbar = findViewById(R.id.topNavbar);
        final View bottomNavbar = findViewById(R.id.bottomNavbar);
        final ScrollView scrollView = findFirstScrollView(root);

        final int topStart = topNavbar != null ? topNavbar.getPaddingStart() : 0;
        final int topTop = topNavbar != null ? topNavbar.getPaddingTop() : 0;
        final int topEnd = topNavbar != null ? topNavbar.getPaddingEnd() : 0;
        final int topBottom = topNavbar != null ? topNavbar.getPaddingBottom() : 0;

        final int botStart = bottomNavbar != null ? bottomNavbar.getPaddingStart() : 0;
        final int botTop = bottomNavbar != null ? bottomNavbar.getPaddingTop() : 0;
        final int botEnd = bottomNavbar != null ? bottomNavbar.getPaddingEnd() : 0;
        final int botBottom = bottomNavbar != null ? bottomNavbar.getPaddingBottom() : 0;

        final int scrollStart = scrollView != null ? scrollView.getPaddingStart() : 0;
        final int scrollTop = scrollView != null ? scrollView.getPaddingTop() : 0;
        final int scrollEnd = scrollView != null ? scrollView.getPaddingEnd() : 0;
        final int scrollBottom = scrollView != null ? scrollView.getPaddingBottom() : 0;

        if (scrollView != null) {
            scrollView.setClipToPadding(false);
        }

        if (root != null) {
            ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
                Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
                boolean keyboardOpen = ime.bottom > bars.bottom;

                if (topNavbar != null) {
                    topNavbar.setPaddingRelative(topStart, topTop + bars.top, topEnd, topBottom);
                }

                if (bottomNavbar != null) {
                    bottomNavbar.setPaddingRelative(botStart, botTop, botEnd, botBottom + bars.bottom);
                    bottomNavbar.setVisibility(keyboardOpen ? View.GONE : View.VISIBLE);
                }

                if (scrollView != null) {
                    int extraBottom = keyboardOpen ? (ime.bottom + 24) : 0;
                    scrollView.setPaddingRelative(scrollStart, scrollTop, scrollEnd, scrollBottom + extraBottom);
                }
                return insets;
            });
            ViewCompat.requestApplyInsets(root);
        }

        // Top bar views
        View brandHome = findViewById(R.id.brandHome);
        TextView navProfile = findViewById(R.id.navProfile);
        TextView navControls = findViewById(R.id.navControls);
        TextView btnAuth = findViewById(R.id.btnAuth);

        if (brandHome != null) brandHome.setOnClickListener(v -> navigateTo(MainActivity.class));
        if (navProfile != null) navProfile.setOnClickListener(v -> navigateTo(ProfileActivity.class));
        if (navControls != null) navControls.setOnClickListener(v -> navigateTo(ControlsActivity.class));

        int emerald = ContextCompat.getColor(this, R.color.btn_login_green);
        int textPrimary = ContextCompat.getColor(this, R.color.text_primary);
        if (navProfile != null) navProfile.setTextColor(activeNavId == R.id.navProfile ? emerald : textPrimary);
        if (navControls != null) navControls.setTextColor(activeNavId == R.id.navControls ? emerald : textPrimary);

        if (btnAuth != null) {
            btnAuth.setOnClickListener(v -> {
                if (session.getSession() != null) {
                    session.clearSession();
                    syncAuthUi();
                    onAuthChanged();
                } else {
                    navigateTo(AuthActivity.class);
                }
            });
            syncAuthUi();
        }

        // Bottom bar views (always visible when keyboard is closed)
        View navPlay = findViewById(R.id.navPlay);
        View navList = findViewById(R.id.navList);
        View navScores = findViewById(R.id.navScores);

        if (navPlay != null) navPlay.setOnClickListener(v -> navigateTo(MainActivity.class));
        if (navList != null) navList.setOnClickListener(v -> navigateTo(LeaderboardActivity.class));
        if (navScores != null) navScores.setOnClickListener(v -> navigateTo(ScoresActivity.class));

        styleBottomTab(R.id.pillPlay, R.id.iconPlay, R.id.labelPlay, activeNavId == R.id.navPlay);
        styleBottomTab(R.id.pillList, R.id.iconList, R.id.labelList, activeNavId == R.id.navList);
        styleBottomTab(R.id.pillScores, R.id.iconScores, R.id.labelScores, activeNavId == R.id.navScores);
    }

    protected void onAuthChanged() {
        // Subclasses may override to refresh account UI immediately after logout
    }

    private ScrollView findFirstScrollView(View view) {
        if (view instanceof ScrollView) return (ScrollView) view;
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                ScrollView found = findFirstScrollView(vg.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private void styleBottomTab(int pillId, int iconId, int labelId, boolean active) {
        FrameLayout pill = findViewById(pillId);
        ImageView icon = findViewById(iconId);
        TextView label = findViewById(labelId);

        int white = ContextCompat.getColor(this, R.color.text_white);
        int muted = ContextCompat.getColor(this, R.color.text_muted);

        if (pill != null) {
            if (active) {
                pill.setBackgroundResource(R.drawable.bg_nav_pill);
            } else {
                pill.setBackgroundColor(Color.TRANSPARENT);
            }
        }
        if (icon != null) {
            ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(active ? white : muted));
        }
        if (label != null) {
            label.setTextColor(active ? white : muted);
        }
    }

    protected void syncAuthUi() {
        TextView btnAuth = findViewById(R.id.btnAuth);
        if (btnAuth != null) {
            boolean loggedIn = session.getSession() != null;
            btnAuth.setText(loggedIn ? R.string.btn_logout : R.string.btn_login);
            int colorRes = loggedIn ? R.color.btn_logout_red : R.color.btn_login_green;
            btnAuth.setTextColor(ContextCompat.getColor(this, colorRes));
        }
    }

    protected void disableTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0);
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
        } else {
            overridePendingTransition(0, 0);
        }
    }

    protected void navigateTo(Class<?> target) {
        if (getClass().equals(target)) return;
        clearFocusAndHideKeyboard();
        Intent intent = new Intent(this, target);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        startActivity(intent);
        disableTransition();
    }

    @Override
    public void finish() {
        super.finish();
        disableTransition();
    }
}
