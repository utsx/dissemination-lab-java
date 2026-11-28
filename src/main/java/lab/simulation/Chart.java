package lab.simulation;

import java.util.List;
import java.util.stream.IntStream;

import lab.algorithms.DisseminationAlgorithm;

final class Chart {
    private static final int LEFT = 80;
    private static final int RIGHT = 818;
    private static final int TOP = 43;
    private static final int BOTTOM = 266;
    private static final int LEGEND_COLUMNS = 6;

    record Point(double x, double y) {}

    record Series(DisseminationAlgorithm method, List<Point> points) {}

    static String render(String title, List<Series> series, String xLabel, String yLabel,
                         double yMin, double yMax, boolean step, int fanout) {
        List<Double> domain = series.getFirst().points().stream().map(Point::x).distinct().sorted().toList();
        double xMin = domain.getFirst();
        double xMax = domain.getLast();
        var xAxis = new Axis(xMin, xMax, LEFT, RIGHT);
        var yAxis = new Axis(yMin, yMax, BOTTOM, TOP);
        int height = 360 + ((series.size() - 1) / LEGEND_COLUMNS) * 22;
        var svg = new StringBuilder("""
                <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 850 %d" role="img">
                <title>%s</title><rect width="850" height="%d" fill="white"/>
                <g fill="#202d3b" font-family="Arial, sans-serif" font-size="14">
                <text x="80" y="24" font-size="18" font-weight="bold">%s</text>
                """.formatted(height, title, height, title));

        for (double value : ticks(yMin, yMax, 5)) {
            double y = yAxis.project(value);
            svg.append("<path d=\"M80 ").append(coord(y)).append("H818\" stroke=\"#dce4ea\"/>");
            text(svg, LEFT - 12, y + 5, "end", Report.number(value));
        }
        List<Double> xTicks = !step && domain.size() <= 8 ? domain : ticks(xMin, xMax, 6);
        for (double value : xTicks) {
            double x = xAxis.project(value);
            svg.append("<path d=\"M").append(coord(x)).append(" 266v5\" stroke=\"#708397\"/>");
            text(svg, x, BOTTOM + 22, "middle", Report.number(value));
        }
        svg.append("""
                <path d="M80 43V266H818" fill="none" stroke="#708397"/>
                <text transform="translate(19 154) rotate(-90)" text-anchor="middle">%s</text>
                """.formatted(yLabel));
        text(svg, (LEFT + RIGHT) / 2.0, 315, "middle", xLabel);

        int legend = 0;
        for (Series line : series) {
            String id = line.method().id();
            String color = color(id);
            String dash = dash(id);
            var path = new StringBuilder();
            boolean connected = false;
            for (Point point : line.points()) {
                if (!Double.isFinite(point.y())) {
                    connected = false;
                    continue;
                }
                double x = coord(xAxis.project(point.x()));
                double y = coord(yAxis.project(point.y()));
                if (!connected) {
                    path.append('M').append(x).append(' ').append(y);
                } else if (step) {
                    path.append('H').append(x).append('V').append(y);
                } else {
                    path.append('L').append(x).append(' ').append(y);
                }
                connected = true;
                if (!step) {
                    svg.append("<circle cx=\"").append(x).append("\" cy=\"").append(y)
                            .append("\" r=\"3.5\" fill=\"white\" stroke=\"").append(color)
                            .append("\" stroke-width=\"2\"/>");
                }
            }
            if (!path.isEmpty()) {
                line(svg, path.toString(), color, dash);
            }
            int legendX = 65 + (legend % LEGEND_COLUMNS) * 126;
            int legendY = 340 + (legend / LEGEND_COLUMNS) * 22;
            line(svg, "M" + legendX + " " + legendY + "h23", color, dash);
            String label = line.method().label(fanout).replace("Gossip ", "");
            text(svg, legendX + 29, legendY + 5, "start", Report.escape(label));
            legend++;
        }
        return svg.append("</g></svg>\n").toString();
    }

    private static List<Double> ticks(double min, double max, int count) {
        return IntStream.range(0, count)
                .mapToObj(index -> index == count - 1 ? max : min + (max - min) * (index / (count - 1.0)))
                .distinct().toList();
    }

    private static void line(StringBuilder svg, String path, String color, String dash) {
        svg.append("<path d=\"").append(path).append("\" fill=\"none\" stroke=\"").append(color)
                .append("\" stroke-width=\"2.5\" stroke-dasharray=\"").append(dash).append("\"/>");
    }

    private static void text(StringBuilder svg, double x, double y, String anchor, String label) {
        svg.append("<text x=\"").append(coord(x)).append("\" y=\"").append(coord(y))
                .append("\" text-anchor=\"").append(anchor).append("\">").append(label).append("</text>");
    }

    private static double coord(double value) {
        return Math.round(value * 100) / 100.0;
    }

    private static String color(String id) {
        return switch (id) {
            case "unicast" -> "#475569";
            case "multicast" -> "#7555a5";
            case "broadcast" -> "#af4d0b";
            case "push" -> "#1e5ca8";
            case "push-fanout" -> "#087d67";
            case "push-pull" -> "#a23766";
            default -> "hsl(" + Math.floorMod(id.hashCode(), 360) + ", 62%, 36%)";
        };
    }

    private static String dash(String id) {
        return switch (id) {
            case "unicast" -> "9 5";
            case "multicast" -> "4 4";
            case "broadcast" -> "12 4 2 4";
            case "push" -> "7 3";
            case "push-fanout" -> "none";
            case "push-pull" -> "2 3";
            default -> "none";
        };
    }

    private record Axis(double min, double max, int start, int end) {
        double project(double value) {
            return min == max ? (start + end) / 2.0 : start + ((value - min) / (max - min)) * (end - start);
        }
    }
}
