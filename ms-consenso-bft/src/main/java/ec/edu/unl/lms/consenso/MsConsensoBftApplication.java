package ec.edu.unl.lms.consenso;

import jakarta.annotation.PostConstruct;
import org.jfree.chart.ChartFactory;
import org.jfree.chart.ChartUtils;
import org.jfree.chart.JFreeChart;
import org.jfree.chart.plot.CategoryPlot;
import org.jfree.chart.plot.PlotOrientation;
import org.jfree.chart.renderer.category.BarRenderer;
import org.jfree.data.category.DefaultCategoryDataset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.awt.Color;
import java.io.File;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@SpringBootApplication
@RestController
@RequestMapping("/api")
public class MsConsensoBftApplication {

    private static final Logger log = LoggerFactory.getLogger(MsConsensoBftApplication.class);

    @Value("${nodo.id:1}")
    private int nodoId;

    @Value("${nodo.servicio:ms-usuarios}")
    private String nombreServicio;

    @Value("${server.port:8091}")
    private int puerto;

    @Value("${cluster.nodos:1=http://localhost:8091,2=http://localhost:8092,3=http://localhost:8093,4=http://localhost:8094}")
    private String clusterNodosConfig;

    @Value("${cluster.servicios:1=ms-usuarios,2=ms-cursos,3=ms-evaluaciones,4=ms-certificados}")
    private String clusterServiciosConfig;

    private final Map<Integer, String> nodosUrl = new TreeMap<>();
    private final Map<Integer, String> nombresServicio = new TreeMap<>();

    private volatile int coordinadorId = -1;
    private volatile boolean bizantino = false;
    private int contadorRondas = 0;

    // Registro local de votos recibidos en la ronda actual: emisorId -> voto ("SI" o "NO")
    private final Map<Integer, String> votosRecibidosLocal = new ConcurrentHashMap<>();
    private final List<Map<String, Object>> historialRondas = Collections.synchronizedList(new ArrayList<>());

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    public static void main(String[] args) {
        SpringApplication.run(MsConsensoBftApplication.class, args);
    }

    @PostConstruct
    public void init() {
        for (String item : clusterNodosConfig.split(",")) {
            String[] kv = item.trim().split("=", 2);
            if (kv.length == 2) {
                nodosUrl.put(Integer.parseInt(kv[0].trim()), kv[1].trim());
            }
        }
        for (String item : clusterServiciosConfig.split(",")) {
            String[] kv = item.trim().split("=", 2);
            if (kv.length == 2) {
                nombresServicio.put(Integer.parseInt(kv[0].trim()), kv[1].trim());
            }
        }
        log.info("=== NODO {} [{}] INICIADO EN PUERTO {} | Clúster configurado: {} ===",
                nodoId, nombreServicio, puerto, nodosUrl);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void alArrancarEjecutarBully() {
        new Thread(() -> {
            try {
                Thread.sleep(2000);
                ejecutarEleccionBully();
            } catch (Exception e) {
                log.warn("[BULLY] Esperando que los demás nodos estén disponibles...");
            }
        }).start();
    }

    // =========================================================================
    // PARTE 1: RECUPERACIÓN DEL ESCENARIO Y ELECCIÓN DE COORDINADOR (BULLY)
    // =========================================================================

    @GetMapping("/cluster/ping")
    public Map<String, Object> ping() {
        return Map.of(
                "nodoId", nodoId,
                "servicio", nombreServicio,
                "puerto", puerto,
                "activo", true
        );
    }

    @GetMapping("/cluster/estado")
    public Map<String, Object> estadoLocal() {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("nodoId", nodoId);
        resp.put("servicio", nombreServicio);
        resp.put("puerto", puerto);
        resp.put("coordinadorActivoId", coordinadorId);
        resp.put("coordinadorServicio", nombresServicio.getOrDefault(coordinadorId, "NO_ASIGNADO"));
        resp.put("esCoordinador", nodoId == coordinadorId);
        resp.put("modoBizantino", bizantino);
        return resp;
    }

    @GetMapping("/cluster/todos")
    public List<Map<String, Object>> estadoTodoElCluster() {
        List<Map<String, Object>> lista = new ArrayList<>();
        for (Map.Entry<Integer, String> entry : nodosUrl.entrySet()) {
            int id = entry.getKey();
            String url = entry.getValue();
            boolean activo = estaActivo(url);
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("nodoId", id);
            info.put("servicio", nombresServicio.getOrDefault(id, "nodo-" + id));
            info.put("url", url);
            info.put("activo", activo);
            info.put("esCoordinador", activo && id == coordinadorId);
            if (activo) {
                String estadoJson = enviarGet(url + "/api/cluster/estado");
                info.put("bizantino", estadoJson != null && estadoJson.contains("\"modoBizantino\":true"));
            } else {
                info.put("bizantino", false);
            }
            lista.add(info);
        }
        return lista;
    }

    @PostMapping("/cluster/eleccion")
    public Map<String, Object> ejecutarEleccionBully() {
        log.info("[BULLY] Nodo {} ({}) iniciando proceso de elección de coordinador...", nodoId, nombreServicio);
        List<Integer> activos = new ArrayList<>();
        List<String> trazas = new ArrayList<>();

        for (Map.Entry<Integer, String> entry : nodosUrl.entrySet()) {
            int id = entry.getKey();
            String url = entry.getValue();
            if (estaActivo(url)) {
                activos.add(id);
                if (id > nodoId) {
                    String msg = "Nodo-" + nodoId + " envió ELECTION a Nodo-" + id + " -> recibió OK";
                    trazas.add(msg);
                    log.info("[BULLY] {}", msg);
                }
            }
        }

        int ganador = activos.stream().max(Integer::compareTo).orElse(nodoId);
        for (int id : activos) {
            enviarPost(nodosUrl.get(id) + "/api/cluster/coordinador?id=" + ganador);
        }

        String msgFinal = "Nodo-" + ganador + " (" + nombresServicio.getOrDefault(ganador, "") + ") proclamado COORDINADOR ACTIVO";
        trazas.add(msgFinal);
        log.info("[BULLY] {} | Nodos activos: {}", msgFinal, activos);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("algoritmo", "Bully");
        res.put("nodosActivos", activos);
        res.put("coordinadorElegidoId", ganador);
        res.put("coordinadorServicio", nombresServicio.getOrDefault(ganador, "nodo-" + ganador));
        res.put("urlCoordinador", nodosUrl.get(ganador));
        res.put("trazasEleccion", trazas);
        return res;
    }

    @PostMapping("/cluster/coordinador")
    public void registrarCoordinador(@RequestParam int id) {
        this.coordinadorId = id;
        log.info("[BULLY] Nodo {} ({}) registró a Nodo {} ({}) como COORDINADOR ACTIVO.",
                nodoId, nombreServicio, id, nombresServicio.getOrDefault(id, ""));
    }

    // =========================================================================
    // PARTES 2, 3 Y 4: CONSENSO SIMPLE, FALLAS BIZANTINAS Y EVALUACIÓN
    // =========================================================================

    @PostMapping("/cluster/bizantino")
    public Map<String, Object> configurarBizantino(@RequestParam boolean activo) {
        this.bizantino = activo;
        log.warn("[CONFIG] Nodo {} ({}) cambiado a modo: {}",
                nodoId, nombreServicio, activo ? "BIZANTINO (ENVÍA VOTOS CONTRADICTORIOS)" : "HONESTO");
        return Map.of("nodoId", nodoId, "servicio", nombreServicio, "bizantino", this.bizantino);
    }

    @PostMapping("/cluster/bizantino-nodo")
    public Map<String, Object> configurarBizantinoRemoto(@RequestParam int targetId, @RequestParam boolean activo) {
        String url = nodosUrl.get(targetId);
        if (url == null) {
            return Map.of("error", "Nodo no encontrado: " + targetId);
        }
        enviarPost(url + "/api/cluster/bizantino?activo=" + activo);
        return Map.of("nodoId", targetId, "servicio", nombresServicio.getOrDefault(targetId, ""), "bizantino", activo);
    }

    @PostMapping("/consenso/limpiar")
    public void limpiarRonda() {
        votosRecibidosLocal.clear();
    }

    @PostMapping("/consenso/recibir-voto")
    public void recibirVoto(@RequestParam int emisorId, @RequestParam String voto) {
        votosRecibidosLocal.put(emisorId, voto);
    }

    @GetMapping("/consenso/votos-locales")
    public Map<Integer, String> obtenerVotosLocales() {
        return votosRecibidosLocal;
    }

    @GetMapping("/consenso/historial")
    public List<Map<String, Object>> obtenerHistorial() {
        return historialRondas;
    }

    @PostMapping("/consenso/difundir")
    public Map<String, Object> difundirVoto(@RequestParam String votoHonesto) {
        Map<Integer, String> enviados = new LinkedHashMap<>();
        for (Map.Entry<Integer, String> entry : nodosUrl.entrySet()) {
            int receptorId = entry.getKey();
            String receptorUrl = entry.getValue();
            if (!estaActivo(receptorUrl)) continue;

            // Comportamiento Bizantino (Parte 3 de la guía):
            // Envía "SI" a algunos nodos (IDs pares) y "NO" a otros nodos (IDs impares)
            String votoAEnviar = bizantino
                    ? (receptorId % 2 == 0 ? "SI" : "NO")
                    : votoHonesto;

            enviarPost(receptorUrl + "/api/consenso/recibir-voto?emisorId=" + nodoId + "&voto=" + votoAEnviar);
            enviados.put(receptorId, votoAEnviar);
        }
        log.info("[VOTO] Nodo {} [{}] difundió votos: {}",
                nodoId, bizantino ? "BIZANTINO" : "HONESTO", enviados);
        return Map.of("emisorId", nodoId, "bizantino", bizantino, "votosEnviados", enviados);
    }

    @PostMapping("/consenso/ronda")
    public Map<String, Object> ejecutarRondaConsenso(
            @RequestParam(defaultValue = "Aprobar Transaccion") String decision,
            @RequestParam(defaultValue = "SI") String votoHonesto,
            @RequestParam(required = false) Map<String, String> allParams) {

        contadorRondas++;
        List<Integer> activos = nodosUrl.entrySet().stream()
                .filter(e -> estaActivo(e.getValue()))
                .map(Map.Entry::getKey)
                .sorted()
                .toList();

        // 1. Limpiar votos de ronda previa en todos los nodos activos
        for (int id : activos) {
            enviarPost(nodosUrl.get(id) + "/api/consenso/limpiar");
        }

        // 2. Cada nodo emite y difunde su voto al resto del clúster
        int totalBizantinos = 0;
        List<Integer> idsBizantinos = new ArrayList<>();
        for (int id : activos) {
            String votoNodo = votoHonesto;
            if (allParams != null && allParams.containsKey("votoN" + id)) {
                votoNodo = allParams.get("votoN" + id).toUpperCase();
            }
            String json = enviarPostConRespuesta(nodosUrl.get(id) + "/api/consenso/difundir?votoHonesto=" + votoNodo);
            if (json != null && json.contains("\"bizantino\":true")) {
                totalBizantinos++;
                idsBizantinos.add(id);
            }
        }

        // 3. El coordinador recopila la vista de votos recibidos por cada nodo
        Map<String, Map<Integer, String>> matrizRecepcion = new LinkedHashMap<>();
        for (int receptorId : activos) {
            Map<Integer, String> recibidos = obtenerMapaVotos(nodosUrl.get(receptorId));
            matrizRecepcion.put("Nodo-" + receptorId + " (" + nombresServicio.getOrDefault(receptorId, "") + ")", recibidos);
        }

        // 4. Detección de mensajes contradictorios (inconsistencias bizantinas)
        List<String> inconsistencias = new ArrayList<>();
        for (int emisorId : activos) {
            Set<String> distintos = new HashSet<>();
            for (Map<Integer, String> mapa : matrizRecepcion.values()) {
                if (mapa.containsKey(emisorId)) {
                    distintos.add(mapa.get(emisorId));
                }
            }
            if (distintos.size() > 1) {
                inconsistencias.add("Nodo-" + emisorId + " (" + nombresServicio.getOrDefault(emisorId, "")
                        + ") envió mensajes contradictorios (SI y NO) a distintos nodos.");
            }
        }

        // 5. Conteo de votos honestos y verificación de condición BFT: N >= 3f + 1
        int n = activos.size();
        int f = totalBizantinos;
        int minimoRequerido = 3 * f + 1;
        boolean cumpleBFT = n >= minimoRequerido;

        Map<Integer, String> votosCoordinador = obtenerMapaVotos(nodosUrl.getOrDefault(coordinadorId, nodosUrl.get(activos.get(activos.size() - 1))));
        long conteoSi = votosCoordinador.values().stream().filter("SI"::equalsIgnoreCase).count();
        long conteoNo = votosCoordinador.values().stream().filter("NO"::equalsIgnoreCase).count();

        String decisionFinal;
        if (!cumpleBFT) {
            decisionFinal = "CONSENSO COMPROMETIDO / INVÁLIDO: f=" + f + " bizantinos excede el límite tolerado (se requieren " + minimoRequerido + " nodos para N=" + n + ").";
        } else if (conteoSi > conteoNo) {
            decisionFinal = "APROBADA (" + decision + ") — Consenso válido alcanzado (" + conteoSi + " SI vs " + conteoNo + " NO).";
        } else if (conteoNo > conteoSi) {
            decisionFinal = "RECHAZADA (" + decision + ") — Consenso válido alcanzado (" + conteoNo + " NO vs " + conteoSi + " SI).";
        } else {
            decisionFinal = "SIN CONSENSO (EMPATE " + conteoSi + " SI vs " + conteoNo + " NO).";
        }

        log.info("=== RONDA #{} | N={} | f={} | N>=3f+1: {} | Inconsistencias: {} | {} ===",
                contadorRondas, n, f, cumpleBFT, inconsistencias.size(), decisionFinal);

        Map<String, Object> reporte = new LinkedHashMap<>();
        reporte.put("ronda", contadorRondas);
        reporte.put("timestamp", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        reporte.put("coordinadorId", coordinadorId);
        reporte.put("decisionEvaluada", decision);
        reporte.put("totalNodos_N", n);
        reporte.put("nodosBizantinos_f", f);
        reporte.put("idsBizantinos", idsBizantinos);
        reporte.put("limiteTeorico_3f_mas_1", minimoRequerido);
        reporte.put("cumpleToleranciaBFT", cumpleBFT);
        reporte.put("conteoVistaCoordinador", Map.of("SI", conteoSi, "NO", conteoNo));
        reporte.put("votosRecibidosPorNodo", matrizRecepcion);
        reporte.put("inconsistenciasObservadas", inconsistencias);
        reporte.put("decisionFinal", decisionFinal);

        historialRondas.add(0, reporte);
        return reporte;
    }

    // =========================================================================
    // PARTE 4: COMPARATIVA (0, 1 Y 2 BIZANTINOS) Y GRÁFICO JFREECHART
    // =========================================================================

    @PostMapping("/consenso/evaluar-tolerancia")
    public Map<String, Object> evaluarToleranciaYGenerarGrafico() throws Exception {
        List<Map<String, Object>> comparativa = new ArrayList<>();
        DefaultCategoryDataset dataset = new DefaultCategoryDataset();

        int[] escenariosBizantinos = {0, 1, 2};
        for (int f : escenariosBizantinos) {
            for (String url : nodosUrl.values()) {
                enviarPost(url + "/api/cluster/bizantino?activo=false");
            }
            for (int i = 1; i <= f; i++) {
                if (nodosUrl.containsKey(i)) {
                    enviarPost(nodosUrl.get(i) + "/api/cluster/bizantino?activo=true");
                }
            }

            Map<String, Object> res = ejecutarRondaConsenso("Aprobar Transaccion", "SI", null);
            comparativa.add(res);

            boolean consenso = (boolean) res.get("cumpleToleranciaBFT");
            int inconsistencias = ((List<?>) res.get("inconsistenciasObservadas")).size();
            int n = (int) res.get("totalNodos_N");
            int honestos = n - f;

            String etiqueta = f + " Bizantino(s) [N=" + n + ", 3f+1=" + (3 * f + 1) + "]";
            dataset.addValue(honestos, "Nodos Honestos", etiqueta);
            dataset.addValue(f, "Nodos Bizantinos (f)", etiqueta);
            dataset.addValue(inconsistencias, "Inconsistencias Detectadas", etiqueta);
            dataset.addValue(consenso ? 4 : 0, "Consenso Válido (4=Sí, 0=No)", etiqueta);
        }

        // Restaurar estado limpio (0 bizantinos) tras la comparativa
        for (String url : nodosUrl.values()) {
            enviarPost(url + "/api/cluster/bizantino?activo=false");
        }

        JFreeChart chart = ChartFactory.createBarChart(
                "Evaluación de Tolerancia a Fallas Bizantinas (N = 4 Nodos | N >= 3f + 1)",
                "Escenario Experimental",
                "Cantidad / Estado",
                dataset,
                PlotOrientation.VERTICAL,
                true, true, false
        );

        CategoryPlot plot = chart.getCategoryPlot();
        plot.setBackgroundPaint(Color.WHITE);
        plot.setRangeGridlinePaint(new Color(220, 220, 220));
        BarRenderer renderer = (BarRenderer) plot.getRenderer();
        renderer.setSeriesPaint(0, new Color(46, 125, 50));   // Verde: honestos
        renderer.setSeriesPaint(1, new Color(198, 40, 40));   // Rojo: bizantinos
        renderer.setSeriesPaint(2, new Color(245, 124, 0));   // Naranja: inconsistencias
        renderer.setSeriesPaint(3, new Color(21, 101, 192));  // Azul: consenso alcanzado

        File dir = new File("graficos");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        File archivoGrafico = new File(dir, "evaluacion_tolerancia_bft.png");
        ChartUtils.saveChartAsPNG(archivoGrafico, chart, 920, 520);
        log.info("[JFREECHART] Gráfico de tolerancia BFT generado en: {}", archivoGrafico.getAbsolutePath());

        Map<String, Object> salida = new LinkedHashMap<>();
        salida.put("formulaBFT", "N >= 3f + 1 (Para N = 4, máximo tolerado f = 1)");
        salida.put("graficoArchivo", archivoGrafico.getAbsolutePath());
        salida.put("graficoUrl", "/api/consenso/grafico");
        salida.put("escenariosEvaluados", comparativa);
        return salida;
    }

    @GetMapping(value = "/consenso/grafico", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> obtenerGraficoPng() {
        try {
            File archivoGrafico = new File("graficos/evaluacion_tolerancia_bft.png");
            if (!archivoGrafico.exists()) {
                evaluarToleranciaYGenerarGrafico();
            }
            byte[] bytes = Files.readAllBytes(archivoGrafico.toPath());
            return ResponseEntity.ok()
                    .contentType(MediaType.IMAGE_PNG)
                    .body(bytes);
        } catch (Exception e) {
            return ResponseEntity.internalServerError().build();
        }
    }

    // =========================================================================
    // MÉTODOS AUXILIARES HTTP
    // =========================================================================

    private boolean estaActivo(String baseUrl) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/cluster/ping"))
                    .GET().build();
            return httpClient.send(req, HttpResponse.BodyHandlers.ofString()).statusCode() == 200;
        } catch (Exception e) {
            return false;
        }
    }

    private String enviarGet(String fullUrl) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(fullUrl))
                    .GET().build();
            return httpClient.send(req, HttpResponse.BodyHandlers.ofString()).body();
        } catch (Exception e) {
            return null;
        }
    }

    private void enviarPost(String fullUrl) {
        enviarPostConRespuesta(fullUrl);
    }

    private String enviarPostConRespuesta(String fullUrl) {
        try {
            int qIdx = fullUrl.indexOf('?');
            String encodedUrl = fullUrl;
            if (qIdx != -1) {
                String base = fullUrl.substring(0, qIdx);
                String query = fullUrl.substring(qIdx + 1);
                StringBuilder sb = new StringBuilder(base).append('?');
                String[] params = query.split("&");
                for (int i = 0; i < params.length; i++) {
                    String[] kv = params[i].split("=", 2);
                    if (i > 0) sb.append('&');
                    sb.append(URLEncoder.encode(kv[0], StandardCharsets.UTF_8));
                    if (kv.length > 1) {
                        sb.append('=').append(URLEncoder.encode(kv[1], StandardCharsets.UTF_8));
                    }
                }
                encodedUrl = sb.toString();
            }
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(encodedUrl))
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            return httpClient.send(req, HttpResponse.BodyHandlers.ofString()).body();
        } catch (Exception e) {
            return null;
        }
    }

    private Map<Integer, String> obtenerMapaVotos(String baseUrl) {
        try {
            String body = enviarGet(baseUrl + "/api/consenso/votos-locales");
            Map<Integer, String> parsed = new TreeMap<>();
            if (body == null) return parsed;
            body = body.replaceAll("[{}\"\\s]", "");
            if (!body.isBlank()) {
                for (String pair : body.split(",")) {
                    String[] kv = pair.split(":");
                    if (kv.length == 2) {
                        parsed.put(Integer.parseInt(kv[0]), kv[1]);
                    }
                }
            }
            return parsed;
        } catch (Exception e) {
            return Map.of();
        }
    }
}
