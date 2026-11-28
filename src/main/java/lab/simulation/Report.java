package lab.simulation;

import static lab.simulation.Simulation.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;

import lab.algorithms.DisseminationAlgorithm;

final class Report {
    static void write(Path output, Config config, int trials,
                      Map<Scenario, Map<DisseminationAlgorithm, ExperimentCommand.Summary>> results,
                      List<DisseminationAlgorithm> algorithms) throws IOException {
        Path figures = Files.createDirectories(output.resolve("figures"));
        List<Scenario> steady = results.keySet().stream().filter(scenario -> scenario.sourceCrash() == 0).toList();
        int nodes = steady.stream().anyMatch(scenario -> scenario.nodes() == 300) ? 300 : steady.getFirst().nodes();
        List<Scenario> sameSize = steady.stream().filter(scenario -> scenario.nodes() == nodes).toList();
        Scenario comparison = sameSize.stream()
                .min(Comparator.comparingDouble(s -> Math.abs(s.loss() - 0.3) + Math.abs(s.failed() - 0.3)))
                .orElseThrow();
        Scenario baseline = new Scenario(nodes, 0, 0, 0);
        String sizes = steady.stream().map(Scenario::nodes).distinct().sorted()
                .map(Report::number).collect(Collectors.joining(", "));
        long runCount = results.values().stream().mapToLong(Map::size).sum() * trials;

        var page = new StringBuilder();
        page.append("""
                <!doctype html>
                <html lang="ru">
                <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>Распространение информации в распределённых системах</title>
                <style>
                :root { color: #202d3b; background: #eff3f6; font: 16px/1.55 system-ui, sans-serif; }
                body { margin: 0; }
                main { max-width: 990px; margin: auto; padding: 42px 38px 64px; background: white; }
                header { border-top: 5px solid #087d67; padding-top: 18px; }
                h1 { max-width: 21em; font-size: clamp(1.9rem, 5vw, 3rem); line-height: 1.08; letter-spacing: -.035em; }
                h2, h3 { color: #172e43; line-height: 1.2; }
                h2 { margin-top: 36px; }
                p, li { max-width: 82ch; }
                a { color: #075e76; text-underline-offset: .16em; }
                figure { margin: 22px 0; border: 1px solid #dce6ec; padding: 12px; break-inside: avoid; }
                figure svg { display: block; width: 100%%; height: auto; }
                figcaption { font-size: .9rem; color: #43566a; }
                table { border-collapse: collapse; width: 100%%; font-size: .9rem; font-variant-numeric: tabular-nums; }
                thead { background: #edf3f6; }
                th, td { padding: 8px; border-bottom: 1px solid #dce6ec; text-align: right; }
                th:first-child { text-align: left; white-space: nowrap; }
                .scroll { overflow-x: auto; }
                @media(max-width: 600px) { main { padding: 18px 14px; } figure { padding: 4px; } }
                @media print { main { padding: 0; } h2, h3 { break-after: avoid; } }
                </style>
                </head>
                <body><main>
                <header><h1>Распространение информации в распределённых системах</h1>
                <p>Java 25 · Размеры сети: %s · Прогонов: %s · Повторов на сочетание: %s</p></header>

                <h2>Модель и методика</h2>
                <p>Один источник знает обновление в момент t = 0. Сеть полносвязная.
                Раунд длится %s модельных мс. Новые доставки фиксируются в конце раунда,
                горизонт измерения составляет %s раундов.</p>
                <ul>
                <li><strong>Single cast.</strong> Источник отправляет обновление одному адресату за раунд.</li>
                <li><strong>Multicast.</strong> Источник обслуживает одну заранее заданную группу до %s адресатов за раунд.</li>
                <li><strong>Broadcast.</strong> Источник отправляет пакет всей сети за первый раунд.
                Для обеих групповых рассылок сеть создаёт отдельную копию для каждого адресата.</li>
                <li><strong>Gossip push.</strong> Каждый живой осведомлённый узел отправляет обновление одному случайному соседу за раунд.
                В варианте с увеличенным fanout он выбирает до %s различных соседей.</li>
                <li><strong>Gossip push–pull.</strong> Осведомлённый узел отправляет обновление, остальные запрашивают его у случайного соседа.
                Сосед отвечает, если знал обновление в начале раунда. Запрос и ответ могут потеряться независимо.</li>
                </ul>
                <p>Прямые рассылки делают одну попытку на адресата. Gossip выбирает адресатов без знания об отказах.
                Каждый раунд использует состояние узлов на его начало. Охват измеряется среди узлов, доживших до конца сценария.
                T₉₅ и T₁₀₀ — первое достижение 95%% и 100%% охвата. Время дано в модельных мс.
                Медиана и p90 рассчитаны по достигшим порога прогонам, P(T) — их доля. Тире означает отсутствие успешных прогонов.</p>
                <p>Трафик включает попытки доставки отдельных копий, запросы и ответы до полного охвата,
                окончания рассылки или горизонта. Одна групповая рассылка считается одной отправкой источника,
                хотя в сети образуется несколько копий.</p>

                <h2>Время, охват и трафик</h2>
                """.formatted(sizes, number(runCount), number(trials), number(config.roundMs()),
                number(config.rounds()), number(config.groupSize()), number(config.fanout())));

        if (results.containsKey(baseline) && !baseline.equals(comparison)) {
            Map<DisseminationAlgorithm, ExperimentCommand.Summary> summaries = results.get(baseline);
            page.append("<h3>").append(label(baseline)).append("</h3>").append(table(summaries, config));
            int baselineRounds = summaries.keySet().stream().anyMatch(method -> method.id().equals("unicast")) ? nodes : 80;
            coverageFigure(page, figures, "coverage-baseline", baseline, summaries, config, baselineRounds);
        }

        Map<DisseminationAlgorithm, ExperimentCommand.Summary> comparisonMethods = results.get(comparison);
        page.append("<h3>").append(label(comparison)).append("</h3>").append(table(comparisonMethods, config));
        coverageFigure(page, figures, "coverage-loss-and-failures", comparison, comparisonMethods, config, 80);
        page.append(analysis(comparison, comparisonMethods, trials, config));

        var gossip = algorithms.stream().filter(DisseminationAlgorithm::isGossip).toList();
        var scale = steady.stream().filter(s -> s.loss() == comparison.loss() && s.failed() == comparison.failed())
                .sorted(Comparator.comparingInt(Scenario::nodes)).toList();
        var failures = sameSize.stream().filter(s -> s.loss() == comparison.loss())
                .sorted(Comparator.comparingDouble(Scenario::failed)).toList();
        var losses = sameSize.stream().filter(s -> s.failed() == comparison.failed())
                .sorted(Comparator.comparingDouble(Scenario::loss)).toList();

        timeFigure(page, figures, "gossip-scale", "Масштабирование gossip · " + faults(comparison), scale,
                Scenario::nodes, "Число узлов", results, gossip, config);
        timeFigure(page, figures, "gossip-node-failures", number(nodes) + " узлов · влияние отказов при "
                        + percent(comparison.loss()) + " потерь", failures,
                s -> 100 * s.failed(), "Исходно отказавшие узлы, %", results, gossip, config);
        timeFigure(page, figures, "gossip-packet-loss", number(nodes) + " узлов · влияние потерь при "
                        + percent(comparison.failed()) + " отказов", losses,
                s -> 100 * s.loss(), "Вероятность потери пакета, %", results, gossip, config);

        var crashed = results.keySet().stream()
                .filter(s -> s.sourceCrash() > 0 && s.nodes() == nodes && s.failed() == comparison.failed())
                .sorted(Comparator.comparingDouble(Scenario::loss)).toList();
        if (!crashed.isEmpty()) {
            var crash = crashed.stream().filter(s -> s.loss() == comparison.loss()).findFirst().orElseThrow();
            page.append("<h2>Отказ источника</h2><p>Источник отключается в начале раунда ")
                    .append(crash.sourceCrash()).append(". Его исключают из знаменателя охвата с момента t = 0. ")
                    .append("После отключения gossip продолжает распространение, если живой узел успел получить копию. ")
                    .append("При отсутствии копий push–pull продолжает слать запросы до горизонта измерения.</p>")
                    .append("<h3>").append(label(crash)).append("</h3>").append(table(results.get(crash), config));
            if (crashed.size() > 1) {
                var series = sweep(crashed, s -> 100 * s.loss(), results, algorithms,
                        summary -> 100 * summary.at100().probability());
                figure(page, figures, "source-crash", number(nodes) + " узлов · отказ источника в раунде "
                                + crash.sourceCrash() + " · " + percent(crash.failed()) + " исходных отказов", series,
                        "Вероятность потери пакета, %", "Полный охват, % прогонов", 0, 100, false,
                        "Доля успешных прогонов. Совпадающие кривые означают одинаковую долю.", config);
            }
        }

        page.append("""
                <h2>Границы сравнения</h2>
                <p>Время определяется раундами модели. Размножение группового пакета и несколько отправок gossip
                укладываются в один раунд. Модель не учитывает очереди, пропускную способность,
                коррелированные потери, восстановление узлов и разделения сети.</p>
                <h2>Данные и воспроизведение</h2>
                <p><a href="runs.csv">Все прогоны</a> · <a href="summary.csv">Сводные метрики</a> ·
                <a href="curves.csv">Кривые охвата</a> · <a href="config.json">Конфигурация и seed</a></p>
                <p>Источники постановки gossip —
                <a href="https://www.cis.upenn.edu/~bcpierce/courses/dd/papers/demers-epidemic.pdf">Demers et al. (1987)</a> и
                <a href="https://archive.cone.informatik.uni-freiburg.de/pubs/rumor.pdf">Karp et al. (2000)</a>.</p>
                </main></body></html>
                """);
        Files.writeString(output.resolve("report.html"), page);
    }

    private static String analysis(Scenario scenario, Map<DisseminationAlgorithm, ExperimentCommand.Summary> summaries,
                                   int trials, Config config) {
        var text = new StringBuilder();
        var broadcast = summaries.entrySet().stream().filter(entry -> entry.getKey().id().equals("broadcast"))
                .map(Map.Entry::getValue).findFirst().orElse(null);
        if (broadcast != null && scenario.loss() > 0) {
            double expected = (1 + (scenario.surviving() - 1) * (1 - scenario.loss())) / scenario.surviving();
            text.append("<p>Broadcast охватил в среднем ").append(percent(broadcast.coverage()))
                    .append(" живых узлов. Для одной попытки на адресата ожидаемый охват равен ")
                    .append(percent(expected)).append(".</p>");
        }
        var gossip = summaries.entrySet().stream().filter(entry -> entry.getKey().isGossip())
                .filter(entry -> entry.getValue().at100().probability() == 1).toList();
        if (!gossip.isEmpty()) {
            var fastest = gossip.stream().min(Comparator.comparingDouble(e -> e.getValue().at100().medianMs()))
                    .orElseThrow();
            text.append("<p>Среди вариантов gossip, достигших полного охвата во всех ").append(number(trials))
                    .append(" прогонах этой серии, минимальная медиана у ").append(escape(fastest.getKey().label(config.fanout())))
                    .append(" — ").append(number(fastest.getValue().at100().medianMs())).append(" мс при ")
                    .append(number(fastest.getValue().packets())).append(" пакетах на прогон в среднем.</p>");
        }
        return text.toString();
    }

    private static String table(Map<DisseminationAlgorithm, ExperimentCommand.Summary> summaries, Config config) {
        var table = new StringBuilder("""
                <div class="scroll"><table><thead><tr><th>Метод</th><th>Охват, сред.</th>
                <th>P(T₉₅)</th><th>T₉₅, мед.</th><th>P(T₁₀₀)</th><th>T₁₀₀, мед.</th>
                <th>T₁₀₀, p90</th><th>Пакеты, сред.</th><th>Отправки источника, сред.</th></tr></thead><tbody>
                """);
        summaries.forEach((method, summary) -> {
            var t95 = summary.at95();
            var t100 = summary.at100();
            table.append("<tr><th scope=\"row\">").append(escape(method.label(config.fanout()))).append("</th>");
            for (String cell : List.of(percent(summary.coverage()), percent(t95.probability()), number(t95.medianMs()),
                    percent(t100.probability()), number(t100.medianMs()), number(t100.p90Ms()),
                    number(summary.packets()), number(summary.sourceSends()))) {
                table.append("<td>").append(cell).append("</td>");
            }
            table.append("</tr>\n");
        });
        return table.append("</tbody></table></div>\n").toString();
    }

    private static void coverageFigure(StringBuilder page, Path figures, String name, Scenario scenario,
                                       Map<DisseminationAlgorithm, ExperimentCommand.Summary> summaries, Config config, int window) throws IOException {
        int rounds = Math.min(config.rounds(), window);
        var series = new ArrayList<Chart.Series>();
        summaries.forEach((method, summary) -> {
            var points = new ArrayList<Chart.Point>();
            for (int round = 0; round <= rounds; round++) {
                points.add(new Chart.Point(round * config.roundMs(), 100 * summary.curve()[round]));
            }
            series.add(new Chart.Series(method, points));
        });
        figure(page, figures, name, label(scenario), series, "Время, мс", "Средний охват, %",
                0, 100, true, "Первые " + number(rounds) + " раундов. Таблица содержит итоговый охват.", config);
    }

    private static void timeFigure(StringBuilder page, Path figures, String name, String title,
                                   List<Scenario> scenarios, ToDoubleFunction<Scenario> x, String xLabel,
                                   Map<Scenario, Map<DisseminationAlgorithm, ExperimentCommand.Summary>> results,
                                   List<DisseminationAlgorithm> gossip, Config config) throws IOException {
        if (scenarios.size() < 2) {
            return;
        }
        var series = sweep(scenarios, x, results, gossip, summary ->
                summary.at100().medianMs() == null ? Double.NaN : summary.at100().medianMs());
        double max = series.stream().flatMap(line -> line.points().stream()).mapToDouble(Chart.Point::y)
                .filter(Double::isFinite).max().orElse(Double.NaN);
        if (Double.isFinite(max)) {
            double yMax = max >= 100 && max < 1e14 ? Math.ceil(max / 100) * 100 : max;
            figure(page, figures, name, title, series, xLabel, "Медиана T₁₀₀, мс", 0,
                    yMax == 0 ? 1 : yMax, false, "В медиану входят только прогоны с полным охватом.", config);
        }
    }

    private static List<Chart.Series> sweep(List<Scenario> scenarios, ToDoubleFunction<Scenario> x,
                                          Map<Scenario, Map<DisseminationAlgorithm, ExperimentCommand.Summary>> results,
                                          List<DisseminationAlgorithm> methods,
                                          ToDoubleFunction<ExperimentCommand.Summary> metric) {
        return methods.stream().filter(results.get(scenarios.getFirst())::containsKey)
                .map(method -> new Chart.Series(method, scenarios.stream()
                        .map(s -> new Chart.Point(x.applyAsDouble(s), metric.applyAsDouble(results.get(s).get(method))))
                        .toList())).toList();
    }

    private static void figure(StringBuilder page, Path figures, String name, String title,
                               List<Chart.Series> series, String xLabel, String yLabel,
                               double yMin, double yMax, boolean step, String caption, Config config) throws IOException {
        String svg = Chart.render(title, series, xLabel, yLabel, yMin, yMax, step, config.fanout());
        Files.writeString(figures.resolve(name + ".svg"), svg);
        page.append("<figure>").append(svg).append("<figcaption>").append(caption).append("</figcaption></figure>\n");
    }

    private static String label(Scenario scenario) {
        return number(scenario.nodes()) + " узлов · " + faults(scenario);
    }

    private static String faults(Scenario scenario) {
        return percent(scenario.loss()) + " потерь · " + percent(scenario.failed()) + " отказов";
    }

    private static String percent(double fraction) {
        return number(100 * fraction) + "%";
    }

    static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    static String number(Number value) {
        if (value == null) {
            return "—";
        }
        double magnitude = Math.abs(value.doubleValue());
        if ((magnitude != 0 && magnitude < 0.001) || magnitude >= 1e12) {
            return String.format(Locale.ROOT, "%.3g", value.doubleValue());
        }
        var formatter = NumberFormat.getNumberInstance(Locale.forLanguageTag("ru"));
        formatter.setMaximumFractionDigits(3);
        return formatter.format(value);
    }
}
