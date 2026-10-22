package com.mycompany.interactive_moss.Python_Scripts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Espectro de una aleación con "moss_engine solapar": todas las fases en una sola muestra,
 * cada una en una fracción del espesor total, y además cada fase sola en su parte de la muestra.
 */
public final class CalcularSolapamiento {
    private static final int CANALES = 512;   // los mismos que "Generar espectro"

    /**
     * Transmisiones calculadas por Nexus. Los "fondos" son la misma muestra sin absorción
     * resonante (f = 0): dividir por ellos da la transmisión normalizada, que vale 1 fuera de las líneas.
     * fases[i] y fasesFondo[i] son la fase i sola, en su capa de fracción × espesor.
     */
    public record Resultado(double[] velocidades, double[] total, double[] totalFondo,
                            double[][] fases, double[][] fasesFondo) {}

    private CalcularSolapamiento() {}

    /**
     * Bloquea hasta que termina el motor: llamar fuera del EDT.
     * fracciones: pesos relativos de las fases (el motor los normaliza); espesorNm: el de la muestra entera.
     * nombre: base de los archivos de intercambio en la carpeta de trabajo (p. ej. "Solapamiento_1").
     */
    public static Resultado calcular(List<ParametrosFase> fases, double[] fracciones, double espesorNm,
            double velocidadMin, double velocidadMax, String nombre) throws IOException, InterruptedException {
        StringBuilder json = new StringBuilder("{\"isotopo\": ")
                .append(ParametrosFase.texto(fases.get(0).isotopo()))
                .append(", \"velocidad_min\": ").append(velocidadMin)
                .append(", \"velocidad_max\": ").append(velocidadMax)
                .append(", \"canales\": ").append(CANALES)
                .append(", \"espesor\": ").append(espesorNm)
                .append(",\n \"fases\": [");
        for (int i = 0; i < fases.size(); i++) {
            json.append(i == 0 ? "\n  " : ",\n  ").append(fases.get(i).json(fracciones[i]));
        }
        json.append("\n]}\n");

        Path entrada = Configuracion.archivoTrabajo(nombre + ".json");
        Path salida = Configuracion.archivoTrabajo(nombre + ".txt");
        Files.writeString(entrada, json, StandardCharsets.UTF_8);

        List<String> comando = Configuracion.comandoMotor();
        comando.addAll(List.of("solapar", "--entrada", entrada.toString(), "--salida", salida.toString()));
        EjecutarPython.ejecutar(comando);
        return leer(salida, fases.size());
    }

    // Columnas: velocidad, total, total_fondo y, por cada fase, faseN y faseN_fondo (con una línea de cabecera)
    private static Resultado leer(Path archivo, int numFases) throws IOException {
        List<double[]> filas = new ArrayList<>();
        List<String> lineas = Files.readAllLines(archivo, StandardCharsets.UTF_8);
        int columnas = 3 + 2 * numFases;
        for (int i = 1; i < lineas.size(); i++) {
            String linea = lineas.get(i).trim();
            if (linea.isEmpty()) continue;
            String[] partes = linea.split("\\s+");
            if (partes.length != columnas) {
                throw new IOException("Línea " + (i + 1) + " de " + archivo + ": " + partes.length
                        + " columnas en lugar de " + columnas);
            }
            double[] fila = new double[columnas];
            for (int j = 0; j < columnas; j++) {
                fila[j] = Double.parseDouble(partes[j]);
            }
            filas.add(fila);
        }
        int n = filas.size();
        double[] v = new double[n], total = new double[n], totalFondo = new double[n];
        double[][] f = new double[numFases][n], fFondo = new double[numFases][n];
        for (int i = 0; i < n; i++) {
            double[] fila = filas.get(i);
            v[i] = fila[0];
            total[i] = fila[1];
            totalFondo[i] = fila[2];
            for (int k = 0; k < numFases; k++) {
                f[k][i] = fila[3 + 2 * k];
                fFondo[k][i] = fila[4 + 2 * k];
            }
        }
        return new Resultado(v, total, totalFondo, f, fFondo);
    }
}
