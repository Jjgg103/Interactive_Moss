package com.mycompany.interactive_moss.Python_Scripts;

import java.io.IOException;
import java.io.Reader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * Rutas externas que usa la aplicación: el motor de cálculo (moss_engine), la
 * carpeta con los archivos de datos y la carpeta de trabajo donde se escriben
 * los resultados.
 *
 * Cada valor se busca, por orden, en:
 *   1. Una propiedad del sistema (-Dmoss.motor=..., -Dmoss.python=..., -Dmoss.scripts=..., -Dmoss.trabajo=...)
 *   2. Una variable de entorno (MOSS_MOTOR, MOSS_PYTHON, MOSS_SCRIPTS, MOSS_TRABAJO)
 *   3. El archivo interactive_moss.properties del directorio de trabajo
 *   4. Un valor por defecto
 *
 * En la versión empaquetada el motor es un ejecutable que ya incluye Python y
 * Nexus, y se encuentra en la carpeta "motor" junto al .jar. En desarrollo, si
 * ese ejecutable no existe, se usa el intérprete de Python con moss_engine.py.
 */
public final class Configuracion {
    private static final String ARCHIVO = "interactive_moss.properties";
    private static final String MOTOR = "moss_engine";
    private static final Properties archivo = cargarArchivo();

    private Configuracion() {}

    /**
     * Comando base para lanzar el motor; se le añaden el subcomando y sus argumentos.
     */
    public static List<String> comandoMotor() {
        List<String> comando = new ArrayList<>();
        String motor = valor("moss.motor", "MOSS_MOTOR", null);
        Path empaquetado = motorEmpaquetado();
        if (motor != null) {
            comando.add(Path.of(expandirHome(motor)).toAbsolutePath().toString());
        } else if (empaquetado != null) {
            comando.add(empaquetado.toString());
        } else {
            comando.add(python());
            comando.add("-u");
            comando.add(archivo(MOTOR + ".py").toString());
        }
        return comando;
    }

    public static String python() {
        String python = expandirHome(valor("moss.python", "MOSS_PYTHON", "python3"));
        // Una ruta relativa (p. ej. venv/bin/python) se resuelve desde el directorio de trabajo
        // de Java, no desde la carpeta de trabajo donde se lanza el proceso
        if (python.contains("/") || python.contains("\\")) {
            python = Path.of(python).toAbsolutePath().toString();
        }
        return python;
    }

    // Carpeta con los scripts y los datos de solo lectura (Materiales.txt, Isotopos.txt, MaterialIsotopo.txt)
    public static Path carpetaScripts() {
        String ruta = valor("moss.scripts", "MOSS_SCRIPTS", null);
        if (ruta != null) {
            return Path.of(expandirHome(ruta)).toAbsolutePath();
        }
        // Versión empaquetada: carpeta "python" junto al .jar
        Path app = carpetaAplicacion();
        if (app != null && Files.isDirectory(app.resolve("python"))) {
            return app.resolve("python");
        }
        return Path.of("python").toAbsolutePath();
    }

    // Ruta de un archivo dentro de la carpeta de scripts
    public static Path archivo(String nombre) {
        return carpetaScripts().resolve(nombre);
    }

    /**
     * Carpeta del usuario donde se escriben el espectro, el log y los fit_id_*.txt de Nexus.
     * La carpeta de instalación no tiene permisos de escritura.
     */
    public static Path carpetaTrabajo() {
        String ruta = valor("moss.trabajo", "MOSS_TRABAJO", null);
        Path carpeta;
        if (ruta != null) {
            carpeta = Path.of(expandirHome(ruta)).toAbsolutePath();
        } else if (System.getenv("LOCALAPPDATA") != null) {
            carpeta = Path.of(System.getenv("LOCALAPPDATA"), "Interactive_Moss");
        } else {
            carpeta = Path.of(System.getProperty("user.home"), ".interactive_moss");
        }
        try {
            Files.createDirectories(carpeta);
        } catch (IOException e) {
            System.out.println("No se pudo crear " + carpeta + ": " + e.getMessage());
        }
        return carpeta;
    }

    // Ruta de un archivo dentro de la carpeta de trabajo
    public static Path archivoTrabajo(String nombre) {
        return carpetaTrabajo().resolve(nombre);
    }

    // Ejecutable del motor incluido con la aplicación, o null si no existe
    private static Path motorEmpaquetado() {
        Path app = carpetaAplicacion();
        if (app == null) return null;
        for (String nombre : new String[] {MOTOR, MOTOR + ".exe"}) {
            Path motor = app.resolve("motor").resolve(nombre);
            if (Files.isRegularFile(motor)) return motor;
        }
        return null;
    }

    // Carpeta que contiene el .jar (o las clases compiladas) de la aplicación
    private static Path carpetaAplicacion() {
        try {
            Path codigo = Path.of(Configuracion.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return Files.isDirectory(codigo) ? codigo : codigo.getParent();
        } catch (URISyntaxException | SecurityException | NullPointerException e) {
            return null;
        }
    }

    // Sustituye "~" al inicio de la ruta por la carpeta personal del usuario
    private static String expandirHome(String ruta) {
        if (ruta.equals("~") || ruta.startsWith("~/")) {
            return System.getProperty("user.home") + ruta.substring(1);
        }
        return ruta;
    }

    private static String valor(String propiedad, String variableEntorno, String porDefecto) {
        String v = System.getProperty(propiedad);
        if (v == null || v.isBlank()) v = System.getenv(variableEntorno);
        if (v == null || v.isBlank()) v = archivo.getProperty(propiedad);
        if (v == null || v.isBlank()) v = porDefecto;
        return v == null ? null : v.trim();
    }

    private static Properties cargarArchivo() {
        Properties p = new Properties();
        Path ruta = Path.of(ARCHIVO);
        if (Files.exists(ruta)) {
            try (Reader r = Files.newBufferedReader(ruta, StandardCharsets.UTF_8)) {
                p.load(r);
            } catch (IOException e) {
                System.out.println("No se pudo leer " + ruta.toAbsolutePath() + ": " + e.getMessage());
            }
        }
        return p;
    }
}
