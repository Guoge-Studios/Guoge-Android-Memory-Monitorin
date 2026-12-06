package com.ges.gamm.ui;

import android.content.Context;
import android.content.res.Configuration;

final class Palette {
    final int surface, card, elevated, text, secondary, outline, primary, onPrimary,
            primaryContainer, onContainer, alert, onAlert, nav;

    Palette(Context context) {
        boolean night = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        surface = night ? 0xFF101713 : 0xFFF5F9F4;
        card = night ? 0xFF19231E : 0xFFFFFFFF;
        elevated = night ? 0xFF25332B : 0xFFEAF2EB;
        text = night ? 0xFFE0EAE2 : 0xFF17231C;
        secondary = night ? 0xFFB4C7BB : 0xFF4F6357;
        outline = night ? 0xFF3B5045 : 0xFFCEDDD3;
        primary = night ? 0xFF8BD7C4 : 0xFF005345;
        onPrimary = night ? 0xFF00382D : 0xFFFFFFFF;
        primaryContainer = night ? 0xFF124B3E : 0xFFCAEFDF;
        onContainer = night ? 0xFFBCFAE5 : 0xFF00382D;
        alert = night ? 0xFF513A1D : 0xFFFFEDCF;
        onAlert = night ? 0xFFFFDDAF : 0xFF563812;
        nav = night ? 0xFF19231E : 0xFFEAF2EB;
    }
}
