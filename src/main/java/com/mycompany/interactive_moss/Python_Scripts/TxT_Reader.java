/*
 * Click nbfs://nbhost/SystemFileSystem/Templates/Licenses/license-default.txt to change this license
 * Click nbfs://nbhost/SystemFileSystem/Templates/Classes/Class.java to edit this template
 */
package com.mycompany.interactive_moss.Python_Scripts;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;

/**
 *
 * @author juan
 */
class TxT_Reader {
    String ruta;
    
    // Getters
    
    public String getRuta() {
        return ruta;
    }
    
    // Setters
    
    public void setRuta(String r) {
        this.ruta = r;
    }
    
    public ArrayList<String> ArxiV() {
        ArrayList<String> lineas = new ArrayList<>(); // Lista para guardar el texto
        
        try (BufferedReader br = new BufferedReader(new FileReader(ruta))) {
            String linea;
            while ((linea = br.readLine()) != null) {
                lineas.add(linea); // Guarda la línea en la lista
            }
        } catch (IOException e) {
            System.out.println("Ocurrió un error al leer el archivo: " + e.getMessage());
        }
        
        return lineas; // Retorna la lista con el contenido
    }
}
