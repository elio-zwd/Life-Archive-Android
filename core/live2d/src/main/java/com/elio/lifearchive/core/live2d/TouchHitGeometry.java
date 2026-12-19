package com.elio.lifearchive.core.live2d;

/** 与 SDK 无关的网格命中计算；只在渲染线程读取当前帧顶点，不缓存会过期的动作边界。 */
final class TouchHitGeometry {
    static boolean contains(float[] vertices, short[] indices, float x, float y) {
        for (int i = 0; i + 2 < indices.length; i += 3) {
            int a = (indices[i] & 0xffff) * 2;
            int b = (indices[i + 1] & 0xffff) * 2;
            int c = (indices[i + 2] & 0xffff) * 2;
            if (a + 1 >= vertices.length || b + 1 >= vertices.length || c + 1 >= vertices.length) continue;
            float cross = edge(vertices[a], vertices[a + 1], vertices[b], vertices[b + 1], vertices[c], vertices[c + 1]);
            if (Math.abs(cross) < 0.000001f) continue;
            float ab = edge(vertices[a], vertices[a + 1], vertices[b], vertices[b + 1], x, y);
            float bc = edge(vertices[b], vertices[b + 1], vertices[c], vertices[c + 1], x, y);
            float ca = edge(vertices[c], vertices[c + 1], vertices[a], vertices[a + 1], x, y);
            if ((ab >= 0 && bc >= 0 && ca >= 0) || (ab <= 0 && bc <= 0 && ca <= 0)) return true;
        }
        return false;
    }

    static boolean isHeadName(String name) {
        String normalized = name.toLowerCase(java.util.Locale.ROOT);
        return normalized.contains("head") || normalized.contains("face") || normalized.contains("头") || normalized.contains("顔");
    }

    static String fallback(float y, float bottom, float top) {
        // 缺少头部声明的模型按角色网格上方三分之一分区，与窗口留白和缩放无关。
        return top > bottom && y >= top - (top - bottom) / 3f ? "HEAD" : "BODY";
    }

    private static float edge(float ax, float ay, float bx, float by, float x, float y) {
        return (x - ax) * (by - ay) - (y - ay) * (bx - ax);
    }
}
