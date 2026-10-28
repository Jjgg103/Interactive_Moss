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
    /**
     * Isótopos que se pueden analizar: los de transición 1/2 → 3/2 (como ⁵⁷Fe y ¹¹⁹Sn) con datos
     * nucleares (DatosIsotopos.txt y NuclearIsotopos.txt, que escribe "moss_engine listar").
     * ⁵⁷Fe primero; si faltan los archivos, solo ⁵⁷Fe.
     */
    public static List<String> isotoposAnalizables() {
        List<String> lista = new ArrayList<>(List.of("Fe57"));
        try {
            java.util.Set<String> nucleares = new java.util.HashSet<>();
            for (String l : Files.readAllLines(Configuracion.archivo("NuclearIsotopos.txt"), StandardCharsets.UTF_8)) {
                if (l.contains("=")) nucleares.add(l.substring(0, l.indexOf('=')).trim());
            }
            for (String l : Files.readAllLines(Configuracion.archivo("DatosIsotopos.txt"), StandardCharsets.UTF_8)) {
                String[] p = l.split("=", 2);
                if (p.length < 2) continue;
                String[] v = p[1].split(";");
                if (v.length == 4 && Double.parseDouble(v[2]) == 0.5 && Double.parseDouble(v[3]) == 1.5
                        && nucleares.contains(p[0].trim()) && !lista.contains(p[0].trim())) {
                    lista.add(p[0].trim());
                }
            }
        } catch (IOException | NumberFormatException e) {
            System.out.println("No se pudieron leer los datos de los isótopos: " + e.getMessage());
        }
        return lista;
    }
    private static final String HUELLAS = "HuellasMateriales.txt";
    private static final String HUELLAS_USUARIO = "HuellasUsuario.txt";
    // Incertidumbre mínima de una huella nueva: la del ajuste no incluye la variación entre
    // muestras (los mismos valores que SIGMA_HUELLA en analisis.py)
    private static final double SIGMA_MIN_IS = 0.04, SIGMA_MIN_QS = 0.06, SIGMA_MIN_CAMPO = 0.6;

    /**
     * Un componente del ajuste, con su desviación típica (s...), tal como se mide: sin la escala
     * de velocidad k ni la referencia del IS δ, que dependen de la hipótesis (ver enEscala).
     * qs es el desdoblamiento del doblete o el 2ε del sextete; qs y campo son NaN si no aplican.
     * distribucion: desviación típica gaussiana del QS (doblete_dist) o del campo (sextete_dist),
     * NaN si el componente no tiene distribución.
     */
    public record Componente(String tipo, double isomerShift, double sIsomerShift, double qs, double sQs,
                             double campo, double sCampo, double anchura, double sAnchura,
                             double fraccion, double sFraccion, double distribucion, double sDistribucion) {
        /** Los valores reales con la escala k y la referencia δ: IS → k·IS + δ; QS, B, Γ y σ → k·valor. */
        public Componente enEscala(double k, double delta) {
            return new Componente(tipo, k * isomerShift + delta, k * sIsomerShift, k * qs, k * sQs,
                    k * campo, k * sCampo, k * anchura, k * sAnchura, fraccion, sFraccion,
                    k * distribucion, k * sDistribucion);
        }

        /** Tipo sin la distribución: "sextete_dist" → "sextete". */
        public String tipoBase() {
            return tipo.replace("_dist", "");
        }

        /** Tipo para mostrar, con la distribución si la hay: "sextete (σB 2.0 T)". */
        public String descripcion() {
            if (Double.isNaN(distribucion)) return tipo;
            return tipoBase().equals("sextete") ? String.format("sextete (σB %.1f T)", distribucion)
                    : String.format("doblete (σQS %.2f)", distribucion);
        }

        /**
         * El sitio en el formato de las huellas: "singlete IS", "doblete IS QS" o "sextete IS 2ε B",
         * con la incertidumbre entre paréntesis (la del ajuste, nunca menor que la mínima). La
         * distribución no se guarda: la huella es el valor medio.
         */
        public String huella() {
            String is = conIncertidumbre(isomerShift, Math.max(sIsomerShift, SIGMA_MIN_IS), 2);
            String q = conIncertidumbre(qs, Math.max(sQs, SIGMA_MIN_QS), 2);
            return switch (tipoBase()) {
                case "singlete" -> "singlete " + is;
                case "doblete" -> "doblete " + is + " " + q;
                default -> "sextete " + is + " " + q + " " + conIncertidumbre(campo, Math.max(sCampo, SIGMA_MIN_CAMPO), 1);
            };
        }
    }

    /** Un componente explicado por un sitio de un material, con la probabilidad de la coincidencia. */
    public record Asignacion(String material, int sitio, String materialNexus, double probabilidad) {}

    /**
     * Una hipótesis: materiales de la biblioteca que explican el espectro, con la escala k y la
     * referencia δ ajustadas (o las conocidas), y la temperatura (K, la conocida o la ajustada).
     * probabilidad es NaN si no hay grados de libertad para confirmarla (veredicto
     * "indeterminado"). asignaciones: componente (desde 0) → sitio.
     */
    public record Hipotesis(String veredicto, String confianza, double probabilidad, int gradosLibertad,
                            double escala, double sEscala, double referencia, double sReferencia,
                            List<String> materiales, Map<Integer, Asignacion> asignaciones, double temperatura) {}

    /**
     * Una descomposición. deltaBic: BIC respecto a la mejor (0 en la mejor). datos y ajuste están
     * normalizados por su línea base; curvas[i] es la transmisión del componente i. hipotesis:
     * de la más a la menos probable (vacía si nada de la biblioteca encaja).
     */
    public record Modelo(double deltaBic, double chi2Reducido, String veredicto, String confianza,
                         double[] datos, double[] ajuste, double[][] curvas, List<Componente> componentes,
                         List<Hipotesis> hipotesis) {}

    /**
     * modelos.get(0) es la mejor descomposición; las demás, alternativas casi igual de buenas.
     * velocidades: las medidas, sin la escala k. info: lo que se hizo con los datos
     * experimentales (calibracion, plegado, escala, referencia_is...).
     */
    public record Resultado(int numMateriales, int descartados, double[] velocidades, List<Modelo> modelos,
                            Map<String, String> info, List<String> avisos) {
        public Modelo mejor() { return modelos.get(0); }

        /** La escala de velocidad es un dato conocido (k fijo). */
        public boolean escalaConocida() {
            String[] e = info.getOrDefault("escala", "1;1").split(";");
            return e[0].equals(e[1]);
        }

        /** La temperatura de la medida es un dato conocido. */
        public boolean temperaturaConocida() {
            return !info.getOrDefault("temperatura", "295;fija").endsWith("libre");
        }

        /** Referencia del IS conocida, o NaN si es libre. */
        public double referenciaConocida() {
            String[] r = info.getOrDefault("referencia_is", "0;fija").split(";", -1);
            return "libre".equals(r[1]) ? Double.NaN : Double.parseDouble(r[0]);
        }
    }

    /** Un sitio refinado con Nexus (σ: error del ajuste, NaN si el parámetro no se ajustó). */
    public record SitioRefinado(int componente, String tipo, double isomerShift, double sIsomerShift,
                                double qs, double sQs, double campo, double sCampo,
                                double ensanchamiento, double sEnsanchamiento, double peso) {}

    /**
     * Una fase de la muestra refinada: una capa de Nexus. fraccion: parte del hierro de la
     * muestra en esta fase (por su espesor). composicionFiable: el material es el real (de Nexus
     * o de la fórmula y densidad de la huella); si no, la fracción es aproximada.
     */
    public record FaseRefinada(String nombre, String materialNexus, double fraccion, double sFraccion,
                               double espesor, double sEspesor, boolean composicionFiable, double lambMoessbauer,
                               List<SitioRefinado> sitios) {}

    /** Resultado de "moss_engine refinar": velocidades reales, datos, ajuste y curva de cada fase sola. */
    public record Refinamiento(double chi2Reducido, int parametros, double segundos, double escala,
                               double referencia, double temperatura, double[] velocidades, double[] datos,
                               double[] ajuste, double[][] curvas, List<FaseRefinada> fases) {}

    private VerificarEspectro() {}

    /**
     * Refina con Nexus el candidato hipotesis (desde 1; 0 = ninguno) de la descomposición modelo
     * (desde 1), con los mismos datos experimentales que la verificación. Bloquea: llamar fuera del EDT.
     */
    public static Refinamiento refinar(File archivo, List<String> datosExperimentales, int modelo, int hipotesis,
                                       String nombre) throws IOException, InterruptedException {
        // datosExperimentales lleva el isótopo (--isotopo): ver PanelDatosExperimentales
        Path datos = Configuracion.archivoTrabajo(nombre + ".txt");
        Path informe = Configuracion.archivoTrabajo(nombre + "_informe.txt");
        List<String> comando = Configuracion.comandoMotor();
        comando.addAll(List.of("refinar", "--archivo", archivo.getAbsolutePath(),
                "--modelo", String.valueOf(modelo), "--hipotesis", String.valueOf(hipotesis),
                "--salida-datos", datos.toString(), "--salida-informe", informe.toString()));
        comando.addAll(datosExperimentales);
        comando.addAll(argumentosHuellas());
        EjecutarPython.ejecutar(comando);
        return leerRefinamiento(Files.readAllLines(informe, StandardCharsets.UTF_8), columnas(datos), "", "");
    }

    /** Un candidato de la comparación con Nexus (ver comparar). */
    public record Candidato(int numero, List<String> materiales, double chi2Reducido, int parametros, double deltaBic,
                            double probabilidad, double chi2Huellas, int explicados, Refinamiento refinamiento) {}

    /**
     * Refina con Nexus los n candidatos más probables de la descomposición modelo y los ordena
     * por el ajuste completo (ver "moss_engine comparar"). Bloquea: llamar fuera del EDT.
     */
    public static List<Candidato> comparar(File archivo, List<String> datosExperimentales, int modelo, int n,
                                           String nombre) throws IOException, InterruptedException {
        Path datos = Configuracion.archivoTrabajo(nombre + ".txt");
        Path informe = Configuracion.archivoTrabajo(nombre + "_informe.txt");
        List<String> comando = Configuracion.comandoMotor();
        comando.addAll(List.of("comparar", "--archivo", archivo.getAbsolutePath(),
                "--modelo", String.valueOf(modelo), "--candidatos", String.valueOf(n),
                "--salida-datos", datos.toString(), "--salida-informe", informe.toString()));
        comando.addAll(datosExperimentales);
        comando.addAll(argumentosHuellas());
        EjecutarPython.ejecutar(comando);

        List<String> lineas = Files.readAllLines(informe, StandardCharsets.UTF_8);
        Map<String, double[]> tabla = columnas(datos);
        List<Candidato> lista = new ArrayList<>();
        for (String linea : lineas) {
            if (!linea.startsWith("candidato=")) continue;
            // h;materiales;χ² reducido;parámetros;ΔBIC;probabilidad;χ² de las huellas;explicados
            String[] c = linea.substring("candidato=".length()).split(";", -1);
            lista.add(new Candidato(Integer.parseInt(c[0]), List.of(c[1].split("\\+")), numero(c[2]),
                    Integer.parseInt(c[3]), numero(c[4]), numero(c[5]), numero(c[6]), Integer.parseInt(c[7]),
                    leerRefinamiento(lineas, tabla, c[0] + ";", c[0])));
        }
        if (lista.isEmpty()) throw new IOException("El motor no devolvió ningún candidato");
        return lista;
    }

    // Columnas de una tabla con cabecera, por nombre
    private static Map<String, double[]> columnas(Path archivo) throws IOException {
        List<String> lineas = Files.readAllLines(archivo, StandardCharsets.UTF_8);
        String[] cabecera = lineas.get(0).trim().split("\\s+");
        int n = lineas.size() - 1;
        double[][] tabla = new double[cabecera.length][n];
        for (int i = 0; i < n; i++) {
            String[] partes = lineas.get(i + 1).trim().split("\\s+");
            for (int j = 0; j < cabecera.length; j++) tabla[j][i] = Double.parseDouble(partes[j]);
        }
        Map<String, double[]> mapa = new HashMap<>();
        for (int j = 0; j < cabecera.length; j++) mapa.put(cabecera[j], tabla[j]);
        return mapa;
    }

    /**
     * Un refinamiento del informe: las líneas refinado, fase y sitio que empiezan por prefijo
     * ("" en "refinar", "h;" para el candidato h de "comparar") y las columnas con ese sufijo.
     */
    private static Refinamiento leerRefinamiento(List<String> lineas, Map<String, double[]> tabla, String prefijo,
                                                 String sufijo) throws IOException {
        String[] general = null;
        List<String[]> fases = new ArrayList<>();
        Map<Integer, List<SitioRefinado>> sitios = new HashMap<>();
        for (String linea : lineas) {
            int igual = linea.indexOf('=');
            if (igual < 0 || !linea.startsWith(prefijo, igual + 1)) continue;
            String[] c = linea.substring(igual + 1 + prefijo.length()).split(";", -1);
            switch (linea.substring(0, igual)) {
                case "refinado" -> general = c;
                case "fase" -> fases.add(c);
                // fase;componente;tipo;IS;σ;QS;σ;B;σ;ensanchamiento;σ;peso
                case "sitio" -> sitios.computeIfAbsent(Integer.parseInt(c[0]), k -> new ArrayList<>()).add(
                        new SitioRefinado(Integer.parseInt(c[1]) - 1, c[2], numero(c[3]), numero(c[4]), numero(c[5]),
                                numero(c[6]), numero(c[7]), numero(c[8]), numero(c[9]), numero(c[10]), numero(c[11])));
                default -> { }
            }
        }
        if (general == null) throw new IOException("El motor no devolvió el refinamiento");
        // nombre;material_nexus;fracción;σ;espesor;σ;fiable;f
        List<FaseRefinada> lista = new ArrayList<>();
        for (int j = 0; j < fases.size(); j++) {
            String[] f = fases.get(j);
            lista.add(new FaseRefinada(f[0], f[1], numero(f[2]), numero(f[3]), numero(f[4]), numero(f[5]),
                    "si".equals(f[6]), numero(f[7]), sitios.getOrDefault(j + 1, List.of())));
        }
        double[][] curvas = new double[lista.size()][];
        for (int j = 0; j < curvas.length; j++) curvas[j] = tabla.get("fase" + (j + 1) + sufijo);
        return new Refinamiento(numero(general[0]), Integer.parseInt(general[1]), numero(general[2]), numero(general[3]),
                numero(general[4]), numero(general[5]), tabla.get("velocidad" + sufijo), tabla.get("datos" + sufijo),
                tabla.get("ajuste" + sufijo), curvas, lista);
    }

    /**
     * Bloquea hasta que termina el motor: llamar fuera del EDT. datosExperimentales: argumentos
     * del motor con el isótopo, la calibración y los datos conocidos (ver PanelDatosExperimentales).
     * nombre: base de los archivos de intercambio en la carpeta de trabajo.
     */
    public static Resultado verificar(File archivo, List<String> datosExperimentales, String nombre)
            throws IOException, InterruptedException {
        Path datos = Configuracion.archivoTrabajo(nombre + ".txt");
        Path informe = Configuracion.archivoTrabajo(nombre + "_informe.txt");
        List<String> comando = Configuracion.comandoMotor();
        comando.addAll(List.of("verificar", "--archivo", archivo.getAbsolutePath(),
                "--salida-datos", datos.toString(), "--salida-informe", informe.toString()));
        comando.addAll(datosExperimentales);
        comando.addAll(argumentosHuellas());
        EjecutarPython.ejecutar(comando);
        return leer(datos, informe);
    }

    /** Argumentos del motor con los archivos de huellas: los de la aplicación y los del usuario. */
    static List<String> argumentosHuellas() {
        return List.of("--huellas", Configuracion.archivo(HUELLAS).toString(), archivoUsuario().toString());
    }

    /** Archivo con las huellas que añade el usuario (en la carpeta de trabajo: la de la aplicación no se puede escribir). */
    public static Path archivoUsuario() {
        return Configuracion.archivoTrabajo(HUELLAS_USUARIO);
    }

    /** "0.25(1)": el valor con la incertidumbre en unidades del último decimal (al menos 1). */
    static String conIncertidumbre(double valor, double sigma, int decimales) {
        long digitos = Math.max(1, Math.round(sigma * Math.pow(10, decimales)));
        return String.format(Locale.ROOT, "%." + decimales + "f(%d)", valor, digitos);
    }

    /**
     * Añade un material a la biblioteca del usuario con los sitios dados (ya en la escala real),
     * su fórmula química y su densidad (g/cm³; las dos opcionales: vacía y NaN), y la temperatura
     * de la medida (K, NaN si no se conoce). Con varios sitios guarda también la razón de sus áreas.
     */
    public static String anadirHuella(String nombreMaterial, String isotopo, List<Componente> sitios, String formula,
                                      double temperatura, double densidad) throws IOException {
        StringBuilder linea = new StringBuilder(nombreMaterial).append(" = - ; ").append(isotopo).append(" ; ");
        double total = sitios.stream().mapToDouble(Componente::fraccion).sum();
        for (int i = 0; i < sitios.size(); i++) {
            if (i > 0) linea.append(" | ");
            linea.append(sitios.get(i).huella());
            if (sitios.size() > 1 && total > 0) {
                linea.append(String.format(Locale.ROOT, " @%.2f", sitios.get(i).fraccion() / total));
            }
        }
        StringBuilder opciones = new StringBuilder();
        if (!Double.isNaN(temperatura)) opciones.append(String.format(Locale.ROOT, "T=%.1f", temperatura));
        if (!Double.isNaN(densidad)) {
            opciones.append(opciones.length() > 0 ? " " : "").append(String.format(Locale.ROOT, "densidad=%.3f", densidad));
        }
        boolean conFormula = formula != null && !formula.isBlank();
        if (conFormula || opciones.length() > 0) linea.append(" ; ").append(conFormula ? formula.trim() : "");
        if (opciones.length() > 0) linea.append(" ; ").append(opciones);
        Path ruta = archivoUsuario();
        if (!Files.exists(ruta)) {
            Files.writeString(ruta, "# Huellas añadidas desde Interactive_Moss (mismo formato que HuellasMateriales.txt)\n",
                    StandardCharsets.UTF_8);
        }
        Files.writeString(ruta, linea + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        return linea.toString();
    }

    private static Resultado leer(Path archivoDatos, Path archivoInforme) throws IOException {
        int materiales = 0, descartados = 0;
        Map<String, String> info = new LinkedHashMap<>();
        List<String> avisos = new ArrayList<>();
        List<String[]> modelos = new ArrayList<>();
        Map<Integer, List<Componente>> componentes = new HashMap<>();
        Map<Integer, List<String[]>> hipotesis = new HashMap<>();
        Map<String, Map<Integer, Asignacion>> asignaciones = new HashMap<>();   // "k;h" → asignaciones
        for (String linea : Files.readAllLines(archivoInforme, StandardCharsets.UTF_8)) {
            int igual = linea.indexOf('=');
            if (igual < 0) continue;
            String clave = linea.substring(0, igual), valor = linea.substring(igual + 1);
            switch (clave) {
                case "materiales" -> materiales = Integer.parseInt(valor);
                case "descartados_formula" -> descartados = Integer.parseInt(valor);
                case "aviso" -> avisos.add(valor);
                case "modelo" -> modelos.add(valor.split(";", -1));
                case "componente" -> {
                    String[] c = valor.split(";", -1);
                    componentes.computeIfAbsent(Integer.parseInt(c[0]), k -> new ArrayList<>()).add(componente(c));
                }
                case "hipotesis" -> {
                    String[] h = valor.split(";", -1);
                    hipotesis.computeIfAbsent(Integer.parseInt(h[0]), k -> new ArrayList<>()).add(h);
                }
                case "asignacion" -> {
                    // k;h;componente (desde 1);material;sitio;material_nexus;probabilidad
                    String[] a = valor.split(";", -1);
                    asignaciones.computeIfAbsent(a[0] + ";" + a[1], k -> new LinkedHashMap<>()).put(Integer.parseInt(a[2]) - 1,
                            new Asignacion(a[3], Integer.parseInt(a[4]), a[5], Double.parseDouble(a[6])));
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
            // hipotesis=k;h;veredicto;confianza;probabilidad;gl;escala;σ;referencia;σ;materiales (separados por +);temperatura
            List<Hipotesis> hips = new ArrayList<>();
            for (String[] h : hipotesis.getOrDefault(k, List.of())) {
                hips.add(new Hipotesis(h[2], h[3], numero(h[4]), Integer.parseInt(h[5]), numero(h[6]), numero(h[7]),
                        numero(h[8]), numero(h[9]), List.of(h[10].split("\\+")),
                        asignaciones.getOrDefault(h[0] + ";" + h[1], Map.of()), numero(h[11])));
            }
            lista.add(new Modelo(Double.parseDouble(m[1]), Double.parseDouble(m[2]), m[3], m[4],
                    columnas.get("datos" + k), columnas.get("ajuste" + k), curvas, comps, hips));
        }
        if (lista.isEmpty()) throw new IOException("El motor no devolvió ninguna descomposición");
        return new Resultado(materiales, descartados, columnas.get("velocidad"), lista, info, avisos);
    }

    // k;tipo;IS;σ;QS;σ;B;σ;anchura;σ;fracción;σ;distribución;σ
    private static Componente componente(String[] c) {
        return new Componente(c[1], numero(c[2]), numero(c[3]), numero(c[4]), numero(c[5]), numero(c[6]), numero(c[7]),
                numero(c[8]), numero(c[9]), numero(c[10]), numero(c[11]),
                c.length > 12 ? numero(c[12]) : Double.NaN, c.length > 13 ? numero(c[13]) : Double.NaN);
    }

    private static double numero(String s) {
        return s.isEmpty() ? Double.NaN : Double.parseDouble(s);
    }
}
