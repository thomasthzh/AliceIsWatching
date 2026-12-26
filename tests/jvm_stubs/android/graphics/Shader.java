package android.graphics;

// Test-only JVM stub for android.graphics.Shader so pure-JVM unit tests (V2UnitTest)
// can initialize Marks static LinearGradient layers on desktop JDK 17 without Robolectric.
public class Shader {
    public enum TileMode { CLAMP, REPEAT, MIRROR, DECAL }
    public Shader() {}
}
