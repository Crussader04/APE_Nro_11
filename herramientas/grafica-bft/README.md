# Gráfica de consenso BFT (APE 11, Parte 4)

Con el API Gateway levantado, descarga la evaluación y genera la gráfica con JFreeChart:

```bash
curl -s "http://localhost:4000/consenso/evaluacion.csv?rondas=20&semilla=11" -o evaluacion.csv
mvn -q compile exec:java -Dexec.args="evaluacion.csv grafica_consenso.png"
```

Requiere Java 17 o superior y Maven. La gráfica muestra, para cada escenario (N nodos, f bizantinos),
el porcentaje de rondas con consenso y el porcentaje con inconsistencias.
