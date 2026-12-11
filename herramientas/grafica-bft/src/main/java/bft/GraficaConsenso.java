package bft;

import java.awt.Color;
import java.awt.Font;
import java.io.File;
import java.text.DecimalFormat;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jfree.chart.ChartFactory;
import org.jfree.chart.ChartUtils;
import org.jfree.chart.JFreeChart;
import org.jfree.chart.labels.StandardCategoryItemLabelGenerator;
import org.jfree.chart.plot.CategoryPlot;
import org.jfree.chart.plot.PlotOrientation;
import org.jfree.chart.renderer.category.BarRenderer;
import org.jfree.chart.renderer.category.StandardBarPainter;
import org.jfree.data.category.DefaultCategoryDataset;

/**
 * APE 11 - Parte 4. Lee el CSV que entrega GET /consenso/evaluacion.csv y
 * genera una gráfica de barras con el porcentaje de rondas con consenso y con
 * inconsistencias para cada escenario (N nodos, f bizantinos).
 *
 * Uso: GraficaConsenso [evaluacion.csv] [grafica_consenso.png]
 */
public class GraficaConsenso {

    public static void main(String[] args) throws IOException {
        Path csv = Path.of(args.length > 0 ? args[0] : "evaluacion.csv");
        File salida = new File(args.length > 1 ? args[1] : "grafica_consenso.png");

        List<String> lineas = Files.readAllLines(csv, StandardCharsets.UTF_8);
        if (lineas.size() < 2) {
            throw new IllegalArgumentException("El CSV no tiene datos: " + csv);
        }

        String[] cabecera = lineas.get(0).trim().split(",");
        Map<String, Integer> columna = new HashMap<>();
        for (int i = 0; i < cabecera.length; i++) {
            columna.put(cabecera[i], i);
        }

        DefaultCategoryDataset datos = new DefaultCategoryDataset();
        for (String linea : lineas.subList(1, lineas.size())) {
            if (linea.isBlank()) continue;
            String[] c = linea.trim().split(",");
            String cumple = c[columna.get("cumple_3f1")].equals("SI") ? "cumple" : "no cumple";
            String escenario = "N=" + c[columna.get("nodos")]
                    + ", f=" + c[columna.get("bizantinos")]
                    + " (" + cumple + " N>=3f+1)";
            datos.addValue(Double.parseDouble(c[columna.get("porcentaje_consenso")]),
                    "% rondas con consenso", escenario);
            datos.addValue(Double.parseDouble(c[columna.get("porcentaje_inconsistencias")]),
                    "% rondas con inconsistencias", escenario);
        }

        JFreeChart grafica = ChartFactory.createBarChart(
                "Consenso según el número de nodos bizantinos (N >= 3f+1)",
                "Escenario",
                "Porcentaje de rondas",
                datos,
                PlotOrientation.VERTICAL,
                true, true, false);

        // Estilo: fondo blanco, barras planas, valores sobre cada barra y
        // etiquetas del eje en dos líneas para que no se corten.
        CategoryPlot plot = grafica.getCategoryPlot();
        plot.setBackgroundPaint(Color.WHITE);
        plot.setRangeGridlinePaint(new Color(0xDD, 0xDD, 0xDD));
        plot.setOutlineVisible(false);
        plot.getRangeAxis().setRange(0, 110);
        plot.getDomainAxis().setMaximumCategoryLabelLines(2);

        BarRenderer barras = (BarRenderer) plot.getRenderer();
        barras.setBarPainter(new StandardBarPainter());
        barras.setShadowVisible(false);
        barras.setItemMargin(0.05);
        barras.setSeriesPaint(0, new Color(0x2E, 0x7D, 0x32)); // consenso: verde
        barras.setSeriesPaint(1, new Color(0xC6, 0x28, 0x28)); // inconsistencias: rojo
        barras.setDefaultItemLabelGenerator(
                new StandardCategoryItemLabelGenerator("{2}%", new DecimalFormat("0.#")));
        barras.setDefaultItemLabelsVisible(true);
        barras.setDefaultItemLabelFont(new Font("SansSerif", Font.BOLD, 13));

        ChartUtils.saveChartAsPNG(salida, grafica, 1000, 560);
        System.out.println("Gráfica guardada en " + salida.getAbsolutePath());
    }
}
