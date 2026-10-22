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
    // argumentos: material, isótopo y opciones de "moss_engine interactivo" (intervalo
    // de velocidades, modo de controles y valores con que arranca la ventana)
    public void run(List<String> argumentos) throws IOException, InterruptedException {
        List<String> comando = Configuracion.comandoMotor();
        comando.add("interactivo");
        comando.addAll(argumentos);
        EjecutarPython.ejecutar(comando);
    }
}
