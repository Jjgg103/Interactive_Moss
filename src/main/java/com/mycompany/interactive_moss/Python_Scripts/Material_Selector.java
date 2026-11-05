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
import java.util.HashMap;
import java.util.Map;
import javax.swing.JLabel;

public class Material_Selector {
    private JComboBox<String> comboBox;
    private String materialSeleccionado;
    private final List<Consumer<String>> oyentes = new ArrayList<>();
    private Map<String, String> isotopos;

    public JPanel crearPanelMaterial() {
        JPanel panel = new JPanel();
        comboBox = new JComboBox<>();

        TxT_Reader lector = new TxT_Reader();
        lector.setRuta(Configuracion.archivo("Materiales.txt").toString());
        ArrayList<String> lineasRaw = lector.ArxiV();

        for (String linea : lineasRaw) {
            String limpia = linea.replace("[", "").replace("]", "").trim();
            String[] partes = limpia.split(",");
            for (String parte : partes) {
                String elemento = parte.replace("'", "").trim();
                if (!elemento.startsWith("__") &&
                    !elemento.equals("clib") &&
                    !elemento.equals("combinations") &&
                    !elemento.isEmpty()) {
                    comboBox.addItem(elemento);
                }
            }
        }

        comboBox.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                materialSeleccionado = (String) comboBox.getSelectedItem();
                for (Consumer<String> oyente : oyentes) oyente.accept(materialSeleccionado);
                System.out.println("Material seleccionado: " + materialSeleccionado);
            }
        });
        
        // Después de llenar el comboBox: por defecto Fe2O3, que da un espectro con resonancia
        // (el primero de la lista, p. ej. Ag con Dy161, sale plano); si no está, el primero
        if (comboBox.getItemCount() > 0) {
            comboBox.setSelectedItem("Fe2O3");
            materialSeleccionado = (String) comboBox.getSelectedItem();
        }

        panel.add(new JLabel("Material:"));
        panel.add(comboBox);
        return panel;
    }

    // Avisa de cada cambio de selección; se llama también ahora con la selección actual
    public void alCambiar(Consumer<String> oyente) {
        oyentes.add(oyente);
        oyente.accept(materialSeleccionado);
    }

    public String getMaterialSeleccionado() {
        return materialSeleccionado;
    }

    // Isótopo Mössbauer que Nexus asigna al material, o null si no tiene ninguno.
    // MaterialIsotopo.txt lo genera "moss_engine listar" con una línea "material=isótopo".
    public String getIsotopoDelMaterial(String material) {
        if (isotopos == null) {
            isotopos = new HashMap<>();
            TxT_Reader lector = new TxT_Reader();
            lector.setRuta(Configuracion.archivo("MaterialIsotopo.txt").toString());
            for (String linea : lector.ArxiV()) {
                String[] partes = linea.split("=");
                if (partes.length == 2) {
                    isotopos.put(partes[0].trim(), partes[1].trim());
                }
            }
        }
        return isotopos.get(material);
    }

    // false si no se pudo leer MaterialIsotopo.txt
    public boolean hayTablaIsotopos() {
        getIsotopoDelMaterial("");
        return !isotopos.isEmpty();
    }
}

