package com.mycompany.interactive_moss;
import com.mycompany.interactive_moss.Python_Scripts.*;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.ExecutionException;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingWorker;

public class Interactive_Moss {

    public static void main(String[] args) {
        Material_Selector selectorMaterial = new Material_Selector();
        Isotope_Selector selectorIsotopo = new Isotope_Selector();
        HyperfineParameter parameterH = new HyperfineParameter();
        RangoVelocidad rango = new RangoVelocidad();

        JPanel panelMaterial = selectorMaterial.crearPanelMaterial();
        JPanel panelIsotopo = selectorIsotopo.crearPanelIsotopo();
        JPanel panelHyperfino = parameterH.crearPanelHyperfine();
        // Los controles físicos dependen del material (cristal, magnetismo) y del isótopo (energía, masa)
        selectorMaterial.alCambiar(parameterH::setMaterial);
        selectorIsotopo.alCambiar(parameterH::setIsotopo);

        // El espectro se escribe en la carpeta del usuario: la de instalación es de solo lectura
        String rutaEspectro = Configuracion.archivoTrabajo("Spectrum.txt").toString();
        SpectrumPanel panelEspectro = SpectrumPanel.cargarDesdeArchivo(rutaEspectro);

        // Recuperamos el botón Generar
        JButton botonGenerar = new JButton("Generar espectro");
        botonGenerar.addActionListener(e -> {
            String material = selectorMaterial.getMaterialSeleccionado();
            String isotopo = selectorIsotopo.getIsotopoSeleccionado();
            
            if (material == null || isotopo == null) {
                JOptionPane.showMessageDialog(null, "Seleccione material e isótopo primero.");
                return;
            }
            
            ModificarScript_Py mdSpy = new ModificarScript_Py();
            mdSpy.setMaterial(material);
            mdSpy.setIsotopo(isotopo);
            mdSpy.setMagneticField(parameterH.getMagneticField());
            mdSpy.setMagneticTheta(parameterH.getMagneticTheta());
            mdSpy.setIsotropic(parameterH.getIsotropic());
            mdSpy.setIsomerShift(parameterH.getIsomerShift());
            mdSpy.setQuadrupole(parameterH.getQuadrupole());
            mdSpy.setQuadrupoleAlpha(parameterH.getQuadrupoleAlpha());
            mdSpy.setQuadrupoleBeta(parameterH.getQuadrupoleBeta());
            mdSpy.setQuadrupoleGamma(parameterH.getQuadrupoleGamma());
            mdSpy.setQuadrupoleAsymmetry(parameterH.getQuadrupoleAsymmetry());
            mdSpy.setBroadening(parameterH.getBroadening());
            mdSpy.setLambMoessbauer(parameterH.getLambMoessbauer());
            mdSpy.setEspesor(parameterH.getEspesor());
            mdSpy.setVelocidades(rango.getMinimo(), rango.getMaximo());

            // Ejecutamos Python fuera del EDT para no congelar la interfaz
            botonGenerar.setEnabled(false);
            botonGenerar.setText("Generando...");
            new SwingWorker<Void, Void>() {
                @Override
                protected Void doInBackground() throws Exception {
                    mdSpy.run(rutaEspectro);
                    return null;
                }

                @Override
                protected void done() {
                    try {
                        get();
                        panelEspectro.actualizarDesdeArchivo(rutaEspectro);
                    } catch (Exception ex) {
                        Throwable causa = ex instanceof ExecutionException && ex.getCause() != null ? ex.getCause() : ex;
                        JOptionPane.showMessageDialog(null,
                            "Error al generar el espectro:\n" + causa.getMessage(),
                            "Error", JOptionPane.ERROR_MESSAGE);
                    } finally {
                        botonGenerar.setEnabled(true);
                        botonGenerar.setText("Generar espectro");
                    }
                }
            }.execute();
        });
        
        JButton botonInteractivo = new JButton("Interactive");
        botonInteractivo.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                String material = selectorMaterial.getMaterialSeleccionado();
                String isotopo = selectorIsotopo.getIsotopoSeleccionado();

                if (material == null || isotopo == null) {
                    JOptionPane.showMessageDialog(null, "Seleccione material e isótopo primero.");
                    return;
                }

                // Se copia el rango ahora: el usuario puede cambiarlo mientras la ventana sigue abierta
                double velocidadMin = rango.getMinimo();
                double velocidadMax = rango.getMaximo();

                // Esperamos al proceso fuera del EDT para no congelar la interfaz
                new SwingWorker<Void, Void>() {
                    @Override
                    protected Void doInBackground() throws Exception {
                        new EjecutarInteractivo().run(material, isotopo, velocidadMin, velocidadMax);
                        return null;
                    }

                    @Override
                    protected void done() {
                        try {
                            get();
                        } catch (Exception ex) {
                            Throwable causa = ex instanceof ExecutionException && ex.getCause() != null ? ex.getCause() : ex;
                            JOptionPane.showMessageDialog(null,
                                "Error en el modo interactivo:\n" + causa.getMessage(),
                                "Error", JOptionPane.ERROR_MESSAGE);
                        }
                    }
                }.execute();
            }
        });
        
        // Pone en el selector el isótopo Mössbauer que corresponde al material elegido
        JButton botonAjustar = new JButton("Ajustar isótopo");
        botonAjustar.setAlignmentX(JButton.CENTER_ALIGNMENT);
        botonAjustar.setToolTipText("Selecciona el isótopo Mössbauer que corresponde al material");
        botonAjustar.addActionListener(e -> {
            String material = selectorMaterial.getMaterialSeleccionado();
            if (material == null) {
                JOptionPane.showMessageDialog(null, "Seleccione un material primero.");
                return;
            }
            if (!selectorMaterial.hayTablaIsotopos()) {
                JOptionPane.showMessageDialog(null,
                    "No se encontró " + Configuracion.archivo("MaterialIsotopo.txt") + ".",
                    "Ajustar isótopo", JOptionPane.ERROR_MESSAGE);
                return;
            }
            String isotopo = selectorMaterial.getIsotopoDelMaterial(material);
            if (isotopo == null) {
                JOptionPane.showMessageDialog(null,
                    "El material " + material + " no tiene un isótopo Mössbauer en la biblioteca de Nexus.\n"
                    + "Su espectro no tendrá absorción resonante y los parámetros hiperfinos no tendrán efecto.",
                    "Ajustar isótopo", JOptionPane.WARNING_MESSAGE);
            } else if (isotopo.equals(selectorIsotopo.getIsotopoSeleccionado())) {
                JOptionPane.showMessageDialog(null,
                    "El isótopo " + isotopo + " ya es el que corresponde a " + material + ".",
                    "Ajustar isótopo", JOptionPane.INFORMATION_MESSAGE);
            } else if (!selectorIsotopo.setIsotopoSeleccionado(isotopo)) {
                JOptionPane.showMessageDialog(null,
                    "El isótopo " + isotopo + " de " + material + " no está en la lista de isótopos.",
                    "Ajustar isótopo", JOptionPane.ERROR_MESSAGE);
            }
        });

        // Intervalo del eje X: lo usan "Generar espectro" y la ventana interactiva
        JButton botonRango = new JButton(rango.descripcion());
        botonRango.setAlignmentX(JButton.CENTER_ALIGNMENT);
        botonRango.setToolTipText("Cambia el intervalo de velocidades del espectro (también en Interactive)");
        botonRango.addActionListener(e -> {
            if (rango.mostrarDialogo(botonRango)) {
                botonRango.setText(rango.descripcion());
                // Recalcula el espectro mostrado con el nuevo intervalo (no hace nada si ya se está generando)
                botonGenerar.doClick();
            }
        });

        // Guardado
        JButton botonGuardar = new JButton("Guardar Datos");
        botonGuardar.addActionListener(e -> {
            // Verificar si el archivo fuente existe antes de intentar guardar
            File archivoOrigen = new File(rutaEspectro);
            if (!archivoOrigen.exists()) {
                JOptionPane.showMessageDialog(null, 
                    "No hay ningún espectro generado para guardar. Por favor genere uno primero.", 
                    "Archivo no encontrado", JOptionPane.WARNING_MESSAGE);
                return;
            }

            // Abrir el selector de archivos
            JFileChooser fileChooser = new JFileChooser();
            fileChooser.setDialogTitle("Guardar Espectro Mössbauer");
            
            int userSelection = fileChooser.showSaveDialog(null);
            
            if (userSelection == JFileChooser.APPROVE_OPTION) {
                File fileToSave = fileChooser.getSelectedFile();
                String rutaDestino = fileToSave.getAbsolutePath();
                
                // Asegurar que tenga la extensión .txt o .csv
                if (!rutaDestino.toLowerCase().endsWith(".txt") && !rutaDestino.toLowerCase().endsWith(".csv")) {
                    rutaDestino += ".txt";
                    fileToSave = new File(rutaDestino);
                }
                
                try {
                    // Copiar el archivo generado a la nueva ruta
                    Files.copy(archivoOrigen.toPath(), fileToSave.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    JOptionPane.showMessageDialog(null, "Espectro guardado exitosamente en:\n" + rutaDestino);
                } catch (Exception ex) {
                    JOptionPane.showMessageDialog(null, 
                        "Ocurrió un error al guardar: " + ex.getMessage(), 
                        "Error de I/O", JOptionPane.ERROR_MESSAGE);
                }
            }
        });

        // Agrupamos Material e Isótopo a la izquierda
        JPanel panelMatIso = new JPanel();
        panelMatIso.setLayout(new BoxLayout(panelMatIso, BoxLayout.Y_AXIS));
        panelMatIso.add(panelMaterial);
        panelMatIso.add(Box.createRigidArea(new Dimension(0, 10)));
        panelMatIso.add(panelIsotopo);
        panelMatIso.add(Box.createRigidArea(new Dimension(0, 10)));
        panelMatIso.add(botonAjustar);
        panelMatIso.add(Box.createRigidArea(new Dimension(0, 10)));
        panelMatIso.add(botonRango);
        panelMatIso.add(Box.createRigidArea(new Dimension(0, 10)));
        // Espesor e inclinación de la muestra: fijos aquí, valen para los dos modos de controles
        panelMatIso.add(parameterH.crearPanelMuestra());
        
        // Panel contenedor de los selectores (Material/Isótopo a la izq, Parámetros a la der)
        JPanel panelSelectores = new JPanel();
        panelSelectores.setLayout(new BoxLayout(panelSelectores, BoxLayout.X_AXIS));
        panelSelectores.add(Box.createRigidArea(new Dimension(10, 0)));
        panelSelectores.add(panelMatIso);
        panelSelectores.add(Box.createRigidArea(new Dimension(20, 0)));
        panelSelectores.add(panelHyperfino);
        panelSelectores.add(Box.createRigidArea(new Dimension(10, 0)));

        // Envolvemos el botón en un FlowLayout para centrarlo
        JPanel panelBoton = new JPanel(new FlowLayout(FlowLayout.CENTER));
        panelBoton.add(botonGenerar);
        panelBoton.add(botonInteractivo);
        panelBoton.add(botonGuardar);

        // Agrupamos los selectores y el botón en un único panel inferior
        JPanel panelInferior = new JPanel(new BorderLayout());
        panelInferior.add(panelSelectores, BorderLayout.CENTER);
        panelInferior.add(panelBoton, BorderLayout.SOUTH);

        // Panel principal reestructurado
        JPanel panelPrincipal = new JPanel(new BorderLayout(10, 10));
        panelPrincipal.add(panelEspectro, BorderLayout.CENTER); 
        panelPrincipal.add(panelInferior, BorderLayout.SOUTH);

        JFrame ventana = new JFrame("Simulador de Espectroscopía Mössbauer");
        ventana.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        ventana.add(panelPrincipal);
        // Tamaño deseado 1000x750, sin pasar del área útil de la pantalla (sin la barra de tareas):
        // en pantallas pequeñas se encoge el gráfico y los controles quedan visibles
        Rectangle area = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        int ancho = Math.min(1000, area.width);
        int alto = Math.min(750, area.height);
        ventana.setSize(ancho, alto);
        ventana.setLocation(area.x + (area.width - ancho) / 2, area.y + (area.height - alto) / 2);
        ventana.setVisible(true);
    }
}