package com.mycompany.interactive_moss.Python_Scripts;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Verificación de un espectro experimental con "moss_engine verificar": el motor lo descompone
 * en singletes, dobletes y sextetes (ajuste analítico, sin Nexus), calcula la incertidumbre de
 * cada parámetro y los compara estadísticamente con las huellas de los materiales
 * (HuellasMateriales.txt, de la aplicación, y HuellasUsuario.txt, las que añade el usuario en
 * la carpeta de trabajo). Si los datos no permiten decidir entre varias descomposiciones,
 * devuelve también las alternativas.
 */
public final class VerificarEspectro {
    public static final String ISOTOPO = "Fe57";   // por ahora, solo Fe57
    private static final String HUELLAS = "HuellasMateriales.txt";
    private static final String HUELLAS_USUARIO = "HuellasUsuario.txt";

    /**
     * Un componente del ajuste, con su desviación típica (s...). qs es el desdoblamiento del
     * doblete o el 2ε del sextete; qs y campo son NaN si no aplican. El IS ya está respecto al
     * α-Fe. material y materialNexus son null si no coincide con ninguna huella; probabilidad
     * es la de la prueba χ² de la coincidencia.
     */
    public record Componente(String tipo, double isomerShift, double sIsomerShift, double qs, double sQs,
                             double campo, double sCampo, double anchura, double sAnchura,
                             double fraccion, double sFraccion,
                             String material, int sitio, String materialNexus, double probabilidad) {
        /** El sitio en el formato de las huellas: "singlete IS", "doblete IS QS" o "sextete IS 2ε B". */
        public String huella() {
            return switch (tipo) {
                case "singlete" -> String.format(Locale.ROOT, "singlete %.2f", isomerShift);
                case "doblete" -> String.format(Locale.ROOT, "doblete %.2f %.2f", isomerShift, qs);
                default -> String.format(Locale.ROOT, "sextete %.2f %.2f %.1f", isomerShift, qs, campo);
            };
        }
    }

    /**
     * Una descomposición. deltaBic: BIC respecto a la mejor (0 en la mejor). datos y ajuste están
     * normalizados por su línea base; curvas[i] es la transmisión del componente i.
     */
    public record Modelo(double deltaBic, double chi2Reducido, String veredicto, double referenciaIs,
                         double[] datos, double[] ajuste, double[][] curvas, List<Componente> componentes) {}

    /**
     * modelos.get(0) es la mejor descomposición; las demás, alternativas casi igual de buenas.
     * info: lo que se hizo con los datos experimentales (calibracion, plegado, referencia_is...).
     */
    public record Resultado(int numMateriales, double[] velocidades, List<Modelo> modelos,
                            Map<String, String> info, List<String> avisos) {
        public Modelo mejor() { return modelos.get(0); }
    }

    private VerificarEspectro() {}

    /**
     * Bloquea hasta que termina el motor: llamar fuera del EDT. datosExperimentales: argumentos
     * del motor con la calibración y los datos conocidos (ver PanelDatosExperimentales).
     * nombre: base de los archivos de intercambio en la carpeta de trabajo.
     */
    public static Resultado verificar(File archivo, List<String> datosExperimentales, String nombre)
            throws IOException, InterruptedException {
        Path datos = Configuracion.archivoTrabajo(nombre + ".txt");
        Path informe = Configuracion.archivoTrabajo(nombre + "_informe.txt");
        List<String> comando = Configuracion.comandoMotor();
        comando.addAll(List.of("verificar", "--archivo", archivo.getAbsolutePath(), "--isotopo", ISOTOPO,
                "--salida-datos", datos.toString(), "--salida-informe", informe.toString()));
        comando.addAll(datosExperimentales);
        comando.addAll(List.of("--huellas", Configuracion.archivo(HUELLAS).toString(), archivoUsuario().toString()));
        EjecutarPython.ejecutar(comando);
        return leer(datos, informe);
    }

    /** Archivo con las huellas que añade el usuario (en la carpeta de trabajo: la de la aplicación no se puede escribir). */
    public static Path archivoUsuario() {
        return Configuracion.archivoTrabajo(HUELLAS_USUARIO);
    }

    /** Añade un material a la biblioteca del usuario con los sitios dados. */
    public static String anadirHuella(String nombreMaterial, List<Componente> sitios) throws IOException {
        StringBuilder linea = new StringBuilder(nombreMaterial).append(" = - ; ").append(ISOTOPO).append(" ; ");
        for (int i = 0; i < sitios.size(); i++) {
            if (i > 0) linea.append(" | ");
            linea.append(sitios.get(i).huella());
        }
        Path ruta = archivoUsuario();
        if (!Files.exists(ruta)) {
            Files.writeString(ruta, "# Huellas añadidas desde Interactive_Moss (mismo formato que HuellasMateriales.txt)\n",
                    StandardCharsets.UTF_8);
        }
        Files.writeString(ruta, linea + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        return linea.toString();
    }

    private static Resultado leer(Path archivoDatos, Path archivoInforme) throws IOException {
        int materiales = 0;
        Map<String, String> info = new LinkedHashMap<>();
        List<String> avisos = new ArrayList<>();
        List<String[]> modelos = new ArrayList<>();
        Map<Integer, List<Componente>> componentes = new HashMap<>();
        for (String linea : Files.readAllLines(archivoInforme, StandardCharsets.UTF_8)) {
            int igual = linea.indexOf('=');
            if (igual < 0) continue;
            String clave = linea.substring(0, igual), valor = linea.substring(igual + 1);
            switch (clave) {
                case "materiales" -> materiales = Integer.parseInt(valor);
                case "aviso" -> avisos.add(valor);
                case "modelo" -> modelos.add(valor.split(";", -1));
                case "componente" -> {
                    String[] c = valor.split(";", -1);
                    componentes.computeIfAbsent(Integer.parseInt(c[0]), k -> new ArrayList<>()).add(componente(c));
                }
                default -> info.put(clave, valor);
            }
        }

        // Columnas: velocidad y, por modelo k, datosk, ajustek y mkcN (con una línea de cabecera)
        List<String> lineas = Files.readAllLines(archivoDatos, StandardCharsets.UTF_8);
        String[] cabecera = lineas.get(0).trim().split("\\s+");
        int n = lineas.size() - 1;
        double[][] tabla = new double[cabecera.length][n];
        for (int i = 0; i < n; i++) {
            String[] partes = lineas.get(i + 1).trim().split("\\s+");
            if (partes.length != cabecera.length) {
                throw new IOException("Línea " + (i + 2) + " de " + archivoDatos + ": " + partes.length
                        + " columnas en lugar de " + cabecera.length);
            }
            for (int j = 0; j < cabecera.length; j++) tabla[j][i] = Double.parseDouble(partes[j]);
        }
        Map<String, double[]> columnas = new HashMap<>();
        for (int j = 0; j < cabecera.length; j++) columnas.put(cabecera[j], tabla[j]);

        List<Modelo> lista = new ArrayList<>();
        for (String[] m : modelos) {
            int k = Integer.parseInt(m[0]);
            List<Componente> comps = componentes.getOrDefault(k, List.of());
            double[][] curvas = new double[comps.size()][];
            for (int i = 0; i < curvas.length; i++) curvas[i] = columnas.get("m" + k + "c" + (i + 1));
            lista.add(new Modelo(Double.parseDouble(m[1]), Double.parseDouble(m[2]), m[3], Double.parseDouble(m[4]),
                    columnas.get("datos" + k), columnas.get("ajuste" + k), curvas, comps));
        }
        if (lista.isEmpty()) throw new IOException("El motor no devolvió ninguna descomposición");
        return new Resultado(materiales, columnas.get("velocidad"), lista, info, avisos);
    }

    // k;tipo;IS;σ;QS;σ;B;σ;anchura;σ;fracción;σ;material;sitio;material_nexus;probabilidad
    private static Componente componente(String[] c) {
        boolean coincide = !c[12].isEmpty();
        return new Componente(c[1], numero(c[2]), numero(c[3]), numero(c[4]), numero(c[5]), numero(c[6]), numero(c[7]),
                numero(c[8]), numero(c[9]), numero(c[10]), numero(c[11]),
                coincide ? c[12] : null, coincide ? Integer.parseInt(c[13]) : 0, coincide ? c[14] : null,
                coincide ? numero(c[15]) : Double.NaN);
    }

    private static double numero(String s) {
        return s.isEmpty() ? Double.NaN : Double.parseDouble(s);
    }
}
