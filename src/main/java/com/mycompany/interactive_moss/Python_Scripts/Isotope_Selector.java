/*
 * Click nbfs://nbhost/SystemFileSystem/Templates/Licenses/license-default.txt to change this license
 * Click nbfs://nbhost/SystemFileSystem/Templates/Classes/Class.java to edit this template
 */
package com.mycompany.interactive_moss.Python_Scripts;

import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import javax.swing.JComboBox;
import javax.swing.JPanel;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.JLabel;

public class Isotope_Selector {
    private JComboBox<String> comboBox;
    private String isotopoSeleccionado;
    private final List<Consumer<String>> oyentes = new ArrayList<>();

    public JPanel crearPanelIsotopo() {
        JPanel panel = new JPanel();
        comboBox = new JComboBox<>();

        TxT_Reader lector = new TxT_Reader();
        lector.setRuta(Configuracion.archivo("Isotopos.txt").toString());
        ArrayList<String> lineasRaw = lector.ArxiV();

        for (String linea : lineasRaw) {
            String limpia = linea.replace("[", "").replace("]", "").trim();
            String[] partes = limpia.split(",");
            for (String parte : partes) {
                String elemento = parte.replace("'", "").trim();
                if (!elemento.startsWith("__") &&
                    !elemento.equals("clib") &&
                    !elemento.equals("combinations") &&
                    !elemento.equals("none") &&
                    !elemento.equals("cnexus") &&
                    !elemento.isEmpty()) {
                    comboBox.addItem(elemento);
                }
            }
        }

        comboBox.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                isotopoSeleccionado = (String) comboBox.getSelectedItem();
                for (Consumer<String> oyente : oyentes) oyente.accept(isotopoSeleccionado);
                System.out.println("Isotopo seleccionado: " + isotopoSeleccionado);
            }
        });
        
        // Después de llenar el comboBox: por defecto Fe57, que da un espectro con resonancia
        // (el primero de la lista, p. ej. Ag con Dy161, sale plano); si no está, el primero
        if (comboBox.getItemCount() > 0) {
            comboBox.setSelectedItem("Fe57");
            isotopoSeleccionado = (String) comboBox.getSelectedItem();
        }

        panel.add(new JLabel("Isotopo:"));
        panel.add(comboBox);
        return panel;
    }

    // Avisa de cada cambio de selección; se llama también ahora con la selección actual
    public void alCambiar(Consumer<String> oyente) {
        oyentes.add(oyente);
        oyente.accept(isotopoSeleccionado);
    }

    public String getIsotopoSeleccionado() {
        return isotopoSeleccionado;
    }

    // Selecciona el isótopo en la lista; devuelve false si no está en ella
    public boolean setIsotopoSeleccionado(String isotopo) {
        for (int i = 0; i < comboBox.getItemCount(); i++) {
            if (comboBox.getItemAt(i).equals(isotopo)) {
                comboBox.setSelectedIndex(i);
                return true;
            }
        }
        return false;
    }
}
