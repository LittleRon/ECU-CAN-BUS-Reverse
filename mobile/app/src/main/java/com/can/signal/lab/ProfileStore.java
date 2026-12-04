package com.can.signal.lab;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

final class ProfileStore {
    static final class EngineProfile {
        String id = UUID.randomUUID().toString();
        String name = "";
        String build = "";
        final List<FrameDef> frames = new ArrayList<>();
        String label() { return build.isEmpty() ? name : name + " · " + build; }
    }

    static final class FrameDef {
        String id;
        String bus = "HS-CAN";
        String meaning = "";
        int length = 8;
        final List<SignalDef> signals = new ArrayList<>();
        FrameDef(String id) { this.id = id; }
    }

    static final class SignalDef {
        String name = "";
        String meaning = "";
        String unit = "";
        String evidence = "";
        int start;
        int length = 2;
        int shift;
        int width = 16;
        boolean little;
        boolean signed;
        double scale = 1;
        double offset;
        String verifiedAt = now();
        final List<String> enums = new ArrayList<>();

        String algorithm() {
            String bytes = length == 1 ? "b" + start : "b" + start + "–b" + (start + length - 1);
            return bytes + " " + (little ? "小端" : "大端") + " · 右移 " + shift + " · " + width
                    + " 位" + (signed ? "有符号" : "无符号") + " · raw × " + number(scale)
                    + (offset < 0 ? " − " : " + ") + number(Math.abs(offset));
        }

        private static String now() { return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date()); }
        private static String number(double value) { return String.format(Locale.US, "%.6g", value); }
    }

    private static final String PREF = "can_signal_lab_profiles";
    private static final String KEY = "profiles";

    static List<EngineProfile> load(Context context) {
        ArrayList<EngineProfile> result = new ArrayList<>();
        String raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, "");
        if (raw.isEmpty()) {
            EngineProfile seed = new EngineProfile();
            seed.name = "MZR 2.5";
            seed.build = "待逆向";
            result.add(seed);
            save(context, result);
            return result;
        }
        try {
            JSONArray profiles = new JSONArray(raw);
            for (int i = 0; i < profiles.length(); i++) result.add(fromJson(profiles.getJSONObject(i)));
        } catch (JSONException ignored) { }
        if (result.isEmpty()) {
            EngineProfile seed = new EngineProfile();
            seed.name = "MZR 2.5";
            seed.build = "待逆向";
            result.add(seed);
        }
        return result;
    }

    static void save(Context context, List<EngineProfile> profiles) {
        JSONArray array = new JSONArray();
        for (EngineProfile profile : profiles) array.put(toJson(profile));
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, array.toString()).apply();
    }

    static JSONObject toJson(EngineProfile profile) {
        JSONObject object = new JSONObject();
        try {
            object.put("schema", 1).put("id", profile.id).put("name", profile.name).put("build", profile.build);
            JSONArray frames = new JSONArray();
            for (FrameDef frame : profile.frames) {
                JSONObject f = new JSONObject().put("id", frame.id).put("bus", frame.bus)
                        .put("meaning", frame.meaning).put("length", frame.length);
                JSONArray signals = new JSONArray();
                for (SignalDef signal : frame.signals) {
                    JSONObject s = new JSONObject().put("name", signal.name).put("meaning", signal.meaning)
                            .put("unit", signal.unit).put("evidence", signal.evidence).put("start", signal.start)
                            .put("length", signal.length).put("shift", signal.shift).put("width", signal.width)
                            .put("little", signal.little).put("signed", signal.signed).put("scale", signal.scale)
                            .put("offset", signal.offset).put("verifiedAt", signal.verifiedAt);
                    JSONArray enums = new JSONArray();
                    for (String item : signal.enums) enums.put(item);
                    s.put("enums", enums);
                    signals.put(s);
                }
                f.put("signals", signals);
                frames.put(f);
            }
            object.put("frames", frames);
        } catch (JSONException ignored) { }
        return object;
    }

    static EngineProfile fromJson(JSONObject object) throws JSONException {
        EngineProfile profile = new EngineProfile();
        profile.id = object.optString("id", profile.id);
        profile.name = object.optString("name", "未命名发动机");
        profile.build = object.optString("build", "");
        JSONArray frames = object.optJSONArray("frames");
        if (frames != null) for (int i = 0; i < frames.length(); i++) {
            JSONObject f = frames.getJSONObject(i);
            FrameDef frame = new FrameDef(f.optString("id", ""));
            frame.bus = f.optString("bus", "HS-CAN");
            frame.meaning = f.optString("meaning", "");
            frame.length = f.optInt("length", 8);
            JSONArray signals = f.optJSONArray("signals");
            if (signals != null) for (int j = 0; j < signals.length(); j++) {
                JSONObject s = signals.getJSONObject(j);
                SignalDef signal = new SignalDef();
                signal.name = s.optString("name", "");
                signal.meaning = s.optString("meaning", "");
                signal.unit = s.optString("unit", "");
                signal.evidence = s.optString("evidence", "");
                signal.start = s.optInt("start", 0);
                signal.length = s.optInt("length", 2);
                signal.shift = s.optInt("shift", 0);
                signal.width = s.optInt("width", 16);
                signal.little = s.optBoolean("little", false);
                signal.signed = s.optBoolean("signed", false);
                signal.scale = s.optDouble("scale", 1);
                signal.offset = s.optDouble("offset", 0);
                signal.verifiedAt = s.optString("verifiedAt", "");
                JSONArray enums = s.optJSONArray("enums");
                if (enums != null) for (int k = 0; k < enums.length(); k++) signal.enums.add(enums.optString(k));
                frame.signals.add(signal);
            }
            if (!frame.id.isEmpty()) profile.frames.add(frame);
        }
        return profile;
    }

    static FrameDef findOrCreate(EngineProfile profile, String id) {
        for (FrameDef frame : profile.frames) if (frame.id.equalsIgnoreCase(id)) return frame;
        FrameDef fresh = new FrameDef(id.toUpperCase(Locale.US));
        profile.frames.add(fresh);
        return fresh;
    }

    static String exportText(EngineProfile profile) {
        try {
            return toJson(profile).toString(2);
        } catch (JSONException ignored) {
            return "";
        }
    }
}
