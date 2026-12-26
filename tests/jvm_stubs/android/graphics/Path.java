package android.graphics;

// Test-only JVM stub for android.graphics.Path so pure-JVM unit tests (V2UnitTest)
// can compile and load IconGlyph, Marks, and NativeArt on desktop JDK 17 without Robolectric.
public class Path {
    public enum FillType { WINDING, EVEN_ODD, INVERSE_WINDING, INVERSE_EVEN_ODD }
    public enum Direction { CW, CCW }
    public enum Op { DIFFERENCE, INTERSECT, UNION, XOR, REVERSE_DIFFERENCE }

    private FillType fillType = FillType.WINDING;
    private boolean empty = true;

    public Path() {}
    public Path(Path src) {
        if (src != null) {
            this.fillType = src.fillType;
            this.empty = src.empty;
        }
    }
    public void reset() { empty = true; }
    public void rewind() { empty = true; }
    public boolean isEmpty() { return empty; }
    public void set(Path src) {
        if (src != null) {
            this.fillType = src.fillType;
            this.empty = src.empty;
        }
    }
    public void setFillType(FillType ft) { this.fillType = ft; }
    public FillType getFillType() { return fillType; }
    public void moveTo(float x, float y) { empty = false; }
    public void lineTo(float x, float y) { empty = false; }
    public void quadTo(float x1, float y1, float x2, float y2) { empty = false; }
    public void cubicTo(float x1, float y1, float x2, float y2, float x3, float y3) { empty = false; }
    public void close() {}
    public void addCircle(float x, float y, float radius, Direction dir) { empty = false; }
    public void addRect(float l, float t, float r, float b, Direction dir) { empty = false; }
    public void addRect(RectF rect, Direction dir) { empty = false; }
    public void addRoundRect(float l, float t, float r, float b, float rx, float ry, Direction dir) { empty = false; }
    public void addRoundRect(RectF rect, float rx, float ry, Direction dir) { empty = false; }
    public void addArc(RectF oval, float startAngle, float sweepAngle) { empty = false; }
    public void addArc(float l, float t, float r, float b, float startAngle, float sweepAngle) { empty = false; }
    public boolean op(Path path, Op op) { empty = false; return true; }
    public boolean op(Path path1, Path path2, Op op) { empty = false; return true; }
}
