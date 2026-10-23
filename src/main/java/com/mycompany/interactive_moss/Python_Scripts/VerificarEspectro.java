package com.mycompany.interactive_moss.Python_Scripts;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Verificación de un espectro experimental con "moss_engine verificar": el motor lo descompone
 * en singletes, dobletes y sextetes (ajuste analítico, sin Nexus) y compara sus parámetros
 * hiperfinos con las huellas de los materiales (HuellasMateriales.txt, de la aplicación, y
 * HuellasUsuario.txt, las que añade el usuario en la carpeta de trabajo).
 */
public final class VerificarEspectro {
    public static final String ISOTOPO = "Fe57";   // por ahora, solo Fe57
    private static final String HUELLAS = "HuellasMateriales.txt";
    private static final String HUELLAS_USUARIO = "HuellasUsuario.txt";

    /**
     * Un componente del ajuste. qs es el desdoblamiento del doblete o el 2ε del sextete; qs y campo
     * son NaN si no aplican. material y materialNexus son null si no coincide con ninguna huella.
     */
    public record Componente(String tipo, double isomerShift, double qs, double campo, double anchura,
                             double fraccion, String material, int sitio, String materialNexus) {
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
     * veredicto: "si" (todo se explica con materiales de la biblioteca), "parcial" o "no".
     * datos y ajuste están normalizados por la línea base; componentes[i] es la transmisión del componente i.
     */
    public record Resultado(String veredicto, double chi2Reducido, int numMateriales,
                            double[] velocidades, double[] datos, double[] ajuste, double[][] curvas,
                            List<Componente> componentes) {}

    private VerificarEspectro() {}

    /**
     * Bloquea hasta que termina el motor: llamar fuera del EDT. calibracion: .cal de Recoil para
     * un espectro por canal, o null. nombre: base de los archivos de intercambio en la carpeta de trabajo.
     */
    public static Resultado verificar(File archivo, File calibracion, String nombre)
            throws IOException, InterruptedException {
        Path datos = Configuracion.archivoTrabajo(nombre + ".txt");
        Path informe = Configuracion.archivoTrabajo(nombre + "_informe.txt");
        List<String> comando = Configuracion.comandoMotor();
        comando.addAll(List.of("verificar", "--archivo", archivo.getAbsolutePath(), "--isotopo", ISOTOPO,
                "--salida-datos", datos.toString(), "--salida-informe", informe.toString()));
        if (calibracion != null) {
            comando.addAll(List.of("--calibracion", calibracion.getAbsolutePath()));
        }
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
        String veredicto = "no";
        double chi2 = Double.NaN;
        int materiales = 0;
        List<Componente> componentes = new ArrayList<>();
        for (String linea : Files.readAllLines(archivoInforme, StandardCharsets.UTF_8)) {
            int igual = linea.indexOf('=');
            if (igual < 0) continue;
            String clave = linea.substring(0, igual), valor = linea.substring(igual + 1);
            switch (clave) {
                case "veredicto" -> veredicto = valor;
                case "chi2_reducido" -> chi2 = Double.parseDouble(valor);
                case "materiales" -> materiales = Integer.parseInt(valor);
                case "componente" -> componentes.add(componente(valor));
                default -> { }
            }
        }

        // Columnas: velocidad, datos, ajuste y una por componente (con una línea de cabecera)
        List<String> lineas = Files.readAllLines(archivoDatos, StandardCharsets.UTF_8);
        int n = lineas.size() - 1, columnas = 3 + componentes.size();
        double[][] tabla = new double[columnas][n];
        for (int i = 0; i < n; i++) {
            String[] partes = lineas.get(i + 1).trim().split("\\s+");
            if (partes.length != columnas) {
                throw new IOException("Línea " + (i + 2) + " de " + archivoDatos + ": " + partes.length
                        + " columnas en lugar de " + columnas);
            }
            for (int j = 0; j < columnas; j++) tabla[j][i] = Double.parseDouble(partes[j]);
        }
        double[][] curvas = new double[componentes.size()][];
        for (int k = 0; k < curvas.length; k++) curvas[k] = tabla[3 + k];
        return new Resultado(veredicto, chi2, materiales, tabla[0], tabla[1], tabla[2], curvas, componentes);
    }

    // tipo;IS;QS;B;anchura;fracción;material;sitio;material_nexus (vacíos si no aplica)
    private static Componente componente(String texto) {
        String[] c = texto.split(";", -1);
        boolean coincide = c.length > 8 && !c[6].isEmpty();
        return new Componente(c[0], Double.parseDouble(c[1]), numero(c[2]), numero(c[3]),
                Double.parseDouble(c[4]), Double.parseDouble(c[5]),
                coincide ? c[6] : null, coincide ? Integer.parseInt(c[7]) : 0, coincide ? c[8] : null);
    }

    private static double numero(String s) {
        return s.isEmpty() ? Double.NaN : Double.parseDouble(s);
    }
}
