/*
 * Click nbfs://nbhost/SystemFileSystem/Templates/Licenses/license-default.txt to change this license
 * Click nbfs://nbhost/SystemFileSystem/Templates/Classes/Class.java to edit this template
 */
package com.mycompany.interactive_moss.Python_Scripts;

/**
 *
 * @author juan
 */
import java.io.IOException;
import java.util.List;

public class EjecutarInteractivo {
    // Bloquea hasta que se cierra la ventana interactiva: llamar fuera del EDT
    // velocidadMin/velocidadMax: intervalo fijo del eje X (mm/s)
    public void run(String material, String isotopo, double velocidadMin, double velocidadMax)
            throws IOException, InterruptedException {
        List<String> comando = Configuracion.comandoMotor();
        // Con "=" para que argparse no tome un valor negativo por una opción
        comando.addAll(List.of("interactivo", material, isotopo,
                "--velocidad-min=" + velocidadMin,
                "--velocidad-max=" + velocidadMax));
        EjecutarPython.ejecutar(comando);
    }
}
