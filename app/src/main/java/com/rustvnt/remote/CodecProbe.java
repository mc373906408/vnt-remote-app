package com.rustvnt.remote;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Locale;

public final class CodecProbe {
    private CodecProbe() {}
    private static boolean hardwareDecoder(MediaCodecInfo info) {
        if (info.isEncoder()) return false;
        if (Build.VERSION.SDK_INT >= 29) {
            return info.isHardwareAccelerated() && !info.isSoftwareOnly() && !info.isAlias();
        }
        return legacyHardwareDecoder(info.getName());
    }

    // API 24–28 has no hardware flag. Accept known vendor decoder families only.
    static boolean legacyHardwareDecoder(String name) {
        String id = name.toLowerCase(Locale.ROOT);
        if (id.contains(".sw.") || id.contains(".swdec") || id.contains(".software.")) return false;
        return id.startsWith("omx.qcom.video.decoder.") || id.startsWith("omx.mtk.video.decoder.")
            || id.startsWith("omx.exynos.") || id.startsWith("omx.hisi.video.decoder.")
            || id.startsWith("omx.nvidia.") || id.startsWith("omx.rk.video_decoder.")
            || id.startsWith("omx.amlogic.") || id.startsWith("omx.intel.hw_vd.");
    }

    public static JSONArray decoders(int width, int height, int fps) {
        JSONArray result = new JSONArray();
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (!hardwareDecoder(info)) continue;
            String name = info.getName();
            for (String type : info.getSupportedTypes()) {
                String codec = type.equalsIgnoreCase("video/avc") ? "h264"
                    : type.equalsIgnoreCase("video/hevc") ? "hevc" : type.equalsIgnoreCase("video/av01") ? "av1" : null;
                if (codec == null) continue;
                try {
                    MediaCodecInfo.VideoCapabilities cap = info.getCapabilitiesForType(type).getVideoCapabilities();
                    int w = align(width, cap.getWidthAlignment()), h = align(height, cap.getHeightAlignment());
                    if (!cap.isSizeSupported(w, h)) continue;
                    int rate = Math.min(fps, cap.getSupportedFrameRatesFor(w, h).getUpper().intValue());
                    if (rate < 1) continue;
                    JSONObject d = new JSONObject().put("codec", codec).put("name", name).put("hardware", true)
                        .put("maxWidth", cap.getSupportedWidths().getUpper()).put("maxHeight", cap.getSupportedHeights().getUpper())
                        .put("maxFps", rate);
                    result.put(d);
                } catch (RuntimeException | org.json.JSONException ignored) { }
            }
        }
        return result;
    }
    private static int align(int value, int alignment) { return ((value + alignment - 1) / alignment) * alignment; }
}
