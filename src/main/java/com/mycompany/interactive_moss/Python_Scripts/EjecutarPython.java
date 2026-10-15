/*
 * Click nbfs://nbhost/SystemFileSystem/Templates/Licenses/license-default.txt to change this license
 * Click nbfs://nbhost/SystemFileSystem/Templates/Classes/Class.java to edit this template
 */
package com.mycompany.interactive_moss.Python_Scripts;

/**
 *
 * @author juan
 */
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

class EjecutarPython {
    // Número de líneas finales de la salida de Python que se muestran en caso de error
    private static final int LINEAS_ERROR = 15;

    // Lanza el motor en la carpeta de trabajo y espera a que termine.
    // Nexus guarda los fit_id_*.txt en el directorio de trabajo del proceso.
    static void ejecutar(List<String> comando) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(comando);
        pb.redirectErrorStream(true);
        pb.directory(Configuracion.carpetaTrabajo().toFile());

        esperar(pb.start());
    }

    // Espera a que termine el proceso mostrando su salida por consola.
    // Si termina con error, lanza una excepción con las últimas líneas de la salida.
    static void esperar(Process proceso) throws IOException, InterruptedException {
        // Leer la salida del script, guardando las últimas líneas por si falla
        Deque<String> ultimasLineas = new ArrayDeque<>();
        try (BufferedReader lector = new BufferedReader(new InputStreamReader(proceso.getInputStream()))) {
            String linea;
            while ((linea = lector.readLine()) != null) {
                System.out.println(linea);
                ultimasLineas.addLast(linea);
                if (ultimasLineas.size() > LINEAS_ERROR) {
                    ultimasLineas.removeFirst();
                }
            }
        }

        int codigoSalida = proceso.waitFor();
        System.out.println("El script finalizó con código: " + codigoSalida);

        if (codigoSalida != 0) {
            throw new IOException("El script de Python terminó con código " + codigoSalida
                    + ":\n" + String.join("\n", ultimasLineas));
        }
    }
}
