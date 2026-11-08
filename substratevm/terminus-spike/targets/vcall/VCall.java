public class VCall {
    interface Shape { double area(); }
    static final class Square implements Shape { public double area() { return 4; } }
    static final class Circle implements Shape { public double area() { return 3.14; } }
    static double total(Shape s) { return s.area(); }
    public static void main(String[] args) {
        Shape s = args.length > 0 ? new Square() : new Circle();
        Object o = new StringBuilder("x");
        System.exit((int) total(s) + o.toString().length());
    }
}
