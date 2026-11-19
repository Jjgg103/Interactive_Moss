package com.mycompany.interactive_moss.Python_Scripts;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * El motor en modo "editor" (python/editor.py): un proceso que se queda abierto con el espectro
 * calibrado y su refinamiento con Nexus cargados, y recalcula el espectro cada vez que se editan
 * las componentes (unos milisegundos, frente al medio segundo largo de arrancar Python e importar
 * Nexus en cada cálculo). Se habla con él por la entrada y la salida estándar: una petición por
 * línea y una respuesta que acaba en "fin".
 *
 * Los métodos bloquean hasta la respuesta: llamarlos fuera del EDT, desde un solo hilo.
 */
public final class MotorEditor implements AutoCloseable {
    /** Parámetros de Nexus de cada componente, en el orden del protocolo. */
    public static final List<String> CLAVES = List.of("is", "qs", "campo", "theta", "beta", "iso", "eta", "ens",
            "sigma", "espesor", "f", "d1", "e1");

    /**
     * Mod Simple: el parámetro clave de la componente j (desde 0) vale k veces el de la componente
     * i más c, al recalcular y al ajustar.
     */
    public record Regla(int j, String clave, int i, double k, double c) {
        String texto() {
            return String.format(Locale.ROOT, "%d:%s=%d*%.8g%+.8g", j, clave, i, k, c);
        }
    }

    /** Una fase de la muestra (una capa de Nexus). materialNexus: "-" si es un material genérico. */
    public record Fase(String nombre, String materialNexus) {}

    /** Una componente: su tipo, su fase (desde 0), su peso en la fase y sus valores (ver CLAVES). */
    public record Componente(String tipo, int fase, double peso, double[] valores) {
        public double valor(String clave) { return valores[CLAVES.indexOf(clave)]; }
        public String tipoBase() { return tipo.replace("_dist", ""); }
    }

    /** Transmisión del modelo, la de cada componente sola y el χ² reducido con los datos. */
    public record Curvas(double chi2Reducido, double[] ajuste, double[][] componentes) {}

    /**
     * El modelo refinado con Nexus: escala k y referencia δ de la velocidad, temperatura, número de
     * parámetros del refinamiento, fases y componentes, reglas del Mod Simple, errores del último
     * ajuste ("i:clave" → σ), velocidades reales y datos normalizados, y las curvas.
     */
    public record Estado(double escala, double referencia, double temperatura, int parametros, List<Fase> fases,
                         List<Componente> componentes, List<Regla> reglas, Map<String, Double> errores,
                         double[] velocidad, double[] datos, Curvas curvas) {}

    private final Process proceso;
    private final BufferedWriter entrada;
    private final BufferedReader salida;

    private MotorEditor(Process proceso) {
        this.proceso = proceso;
        entrada = new BufferedWriter(new OutputStreamWriter(proceso.getOutputStream(), StandardCharsets.UTF_8));
        salida = new BufferedReader(new InputStreamReader(proceso.getInputStream(), StandardCharsets.UTF_8));
    }

    /**
     * Arranca el motor con el espectro y los datos experimentales de la calibración (los mismos
     * argumentos que VerificarEspectro.verificar) y espera a que tenga la descomposición lista.
     */
    public static MotorEditor iniciar(File archivo, List<String> datosExperimentales) throws IOException {
        List<String> comando = Configuracion.comandoMotor();
        comando.addAll(List.of("editor", "--archivo", archivo.getAbsolutePath()));
        comando.addAll(datosExperimentales);
        comando.addAll(VerificarEspectro.argumentosHuellas());
        ProcessBuilder pb = new ProcessBuilder(comando);
        pb.directory(Configuracion.carpetaTrabajo().toFile());
        MotorEditor motor = new MotorEditor(pb.start());
        // Los mensajes del motor (y los de Nexus) van por la salida de errores: a la consola
        Thread mensajes = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(motor.proceso.getErrorStream(),
                    StandardCharsets.UTF_8))) {
                String linea;
                while ((linea = r.readLine()) != null) System.out.println("[editor] " + linea);
            } catch (IOException e) {
                // el proceso terminó
            }
        }, "editor-mensajes");
        mensajes.setDaemon(true);
        mensajes.start();
        try {
            motor.respuesta();
        } catch (IOException e) {
            motor.close();
            throw e;
        }
        return motor;
    }

    /** Refina con Nexus el candidato hipotesis (desde 1; 0 = ninguno) de la descomposición modelo (desde 1). */
    public Estado cargar(int modelo, int hipotesis) throws IOException {
        return estado(pedir("cargar " + modelo + " " + hipotesis));
    }

    /** Recalcula el espectro con los valores de cada componente (ver CLAVES). */
    public Curvas calcular(List<double[]> componentes) throws IOException {
        return curvas(pedir("calcular " + texto(componentes)));
    }

    /** Vuelve al refinamiento del último candidato cargado (deshace las ediciones, los ajustes y las añadidas). */
    public Estado restaurar() throws IOException {
        return estado(pedir("restaurar"));
    }

    /**
     * Ajusta con Nexus, desde los valores dados, los parámetros libres: "i:clave" con la
     * componente desde 0 (is, qs, campo, eta, ens, espesor, sigma, d1 o e1). El resto queda fijo;
     * los ligados por una regla siguen a su referencia.
     */
    public Estado ajustar(List<String> libres, List<double[]> componentes) throws IOException {
        return estado(pedir("ajustar " + (libres.isEmpty() ? "-" : String.join(",", libres)) + " " + texto(componentes)));
    }

    /**
     * Añade una componente (singlete, doblete, sextete, doblete_dist o sextete_dist) con su IS, QS
     * (o 2ε) y campo, en una fase propia de material genérico; los demás valores los pone el motor.
     * componentes: los valores actuales de las que ya hay.
     */
    public Estado anadir(String tipo, double is, double qs, double campo, List<double[]> componentes) throws IOException {
        String valores = String.format(Locale.ROOT, "%.8g %.8g %.8g", is, qs, campo);
        return estado(pedir("anadir " + tipo + " " + valores + " " + texto(componentes)));
    }

    /**
     * Pone las reglas del Mod Simple (sustituyen a las anteriores; vacía: ninguna) y responde el
     * estado con los valores de los parámetros ligados ya aplicados.
     */
    public Estado restringir(List<Regla> reglas, List<double[]> componentes) throws IOException {
        List<String> partes = new ArrayList<>();
        for (Regla r : reglas) partes.add(r.texto());
        return estado(pedir("restringir " + (partes.isEmpty() ? "-" : String.join(";", partes)) + " " + texto(componentes)));
    }

    /** Quita la componente i (desde 0), que debe ser una de las añadidas. */
    public Estado quitar(int i, List<double[]> componentes) throws IOException {
        return estado(pedir("quitar " + i + " " + texto(componentes)));
    }

    @Override
    public void close() {
        try {
            entrada.write("salir\n");
            entrada.flush();
        } catch (IOException e) {
            // ya había terminado
        }
        try {
            if (!proceso.waitFor(2, TimeUnit.SECONDS)) proceso.destroy();
        } catch (InterruptedException e) {
            proceso.destroy();
            Thread.currentThread().interrupt();
        }
    }

    private static String texto(List<double[]> componentes) {
        List<String> partes = new ArrayList<>();
        for (double[] c : componentes) {
            List<String> pares = new ArrayList<>();
            for (int k = 0; k < CLAVES.size(); k++) pares.add(CLAVES.get(k) + "=" + String.format(Locale.ROOT, "%.8g", c[k]));
            partes.add(String.join(",", pares));
        }
        return String.join(" ", partes);
    }

    private List<String> pedir(String peticion) throws IOException {
        entrada.write(peticion);
        entrada.write('\n');
        entrada.flush();
        return respuesta();
    }

    // Líneas de la respuesta hasta "fin"; IOException con el mensaje del motor si es un error
    private List<String> respuesta() throws IOException {
        List<String> lineas = new ArrayList<>();
        String linea;
        while ((linea = salida.readLine()) != null && !linea.equals("fin")) lineas.add(linea);
        if (linea == null) throw new IOException("El motor del editor terminó (ver la consola)");
        for (String l : lineas) {
            if (l.startsWith("error=")) throw new IOException(l.substring("error=".length()));
        }
        return lineas;
    }

    private static Estado estado(List<String> lineas) throws IOException {
        String[] general = null;
        List<Fase> fases = new ArrayList<>();
        List<Componente> componentes = new ArrayList<>();
        List<Regla> reglas = new ArrayList<>();
        Map<String, Double> errores = new HashMap<>();
        double[] velocidad = null, datos = null;
        for (String l : lineas) {
            int igual = l.indexOf('=');
            if (igual < 0) continue;
            String clave = l.substring(0, igual), valor = l.substring(igual + 1);
            switch (clave) {
                case "general" -> general = valor.split(";");
                case "fase" -> {
                    String[] f = valor.split(";", -1);
                    fases.add(new Fase(f[0], f[1]));
                }
                case "componente" -> {
                    // tipo;fase;peso;valores de CLAVES
                    String[] c = valor.split(";", -1);
                    double[] v = new double[CLAVES.size()];
                    for (int k = 0; k < v.length; k++) v[k] = Double.parseDouble(c[3 + k]);
                    componentes.add(new Componente(c[0], Integer.parseInt(c[1]), Double.parseDouble(c[2]), v));
                }
                case "regla" -> {
                    // j;clave;i;k;c
                    String[] r = valor.split(";");
                    reglas.add(new Regla(Integer.parseInt(r[0]), r[1], Integer.parseInt(r[2]),
                            Double.parseDouble(r[3]), Double.parseDouble(r[4])));
                }
                case "error_ajuste" -> {
                    String[] e = valor.split(";");
                    errores.put(e[0], Double.parseDouble(e[1]));
                }
                case "velocidad" -> velocidad = numeros(valor);
                case "datos" -> datos = numeros(valor);
                default -> { }
            }
        }
        if (general == null || velocidad == null) throw new IOException("Respuesta incompleta del motor del editor");
        return new Estado(Double.parseDouble(general[0]), Double.parseDouble(general[1]), Double.parseDouble(general[2]),
                Integer.parseInt(general[3]), fases, componentes, reglas, errores, velocidad, datos, curvas(lineas));
    }

    private static Curvas curvas(List<String> lineas) {
        double chi2 = Double.NaN;
        double[] ajuste = null;
        List<double[]> solas = new ArrayList<>();
        for (String l : lineas) {
            if (l.startsWith("chi2=")) chi2 = Double.parseDouble(l.substring(5));
            else if (l.startsWith("ajuste=")) ajuste = numeros(l.substring(7));
            else if (l.startsWith("curva=")) solas.add(numeros(l.substring(6)));
        }
        return new Curvas(chi2, ajuste, solas.toArray(new double[0][]));
    }

    private static double[] numeros(String lista) {
        String[] partes = lista.split(",");
        double[] v = new double[partes.length];
        for (int i = 0; i < v.length; i++) v[i] = Double.parseDouble(partes[i]);
        return v;
    }
}
