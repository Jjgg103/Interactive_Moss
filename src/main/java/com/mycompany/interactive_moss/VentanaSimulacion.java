package com.mycompany.interactive_moss;

import com.mycompany.interactive_moss.Python_Scripts.*;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JInternalFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.SwingWorker;

/**
 * Una ventana de simulación del escritorio: material, isótopo, controles (de Nexus o
 * físicos), espectro y ventana interactiva propios, independientes de las demás ventanas.
 * Cada una es una fase de la aleación cuando se solapan los espectros. La velocidad (eje X)
 * también es propia de cada ventana, para analizar cada fase por separado: con los controles
 * físicos sale del transductor, y el espectro se puede ver por canal o plegado.
 */
public class VentanaSimulacion extends JInternalFrame {
    private final int numero;
    private final Material_Selector selectorMaterial = new Material_Selector();
    private final Isotope_Selector selectorIsotopo = new Isotope_Selector();
    private final HyperfineParameter parameterH = new HyperfineParameter();
    // Cada ventana escribe su propio archivo en la carpeta del usuario
    private final String rutaEspectro;
    private final String rutaCanales;   // con forma de onda: espectro por canal, sin plegar
    private final SpectrumPanel panelEspectro;
    // Vista del espectro cuando se generó con una forma de onda: plegado (velocidad) o por canal
    private final JPanel barraVista = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
    private final JRadioButton vistaPlegado = new JRadioButton("Plegado (velocidad)", true);
    private final JRadioButton vistaCanal = new JRadioButton("Por canal (multicanal)");
    private final JLabel lblOnda = new JLabel();
    private boolean hayCanales = false;
    private final JButton botonGenerar = new JButton("Generar espectro");

    // Del último espectro generado (solo se tocan en el EDT): la fase para el solapamiento y los
    // argumentos de la ventana interactiva, que arranca con su modo de controles y sus valores
    private ParametrosFase ultimaFase;
    private List<String> ultimoInteractivo;

    public VentanaSimulacion(int numero) {
        super("", true, true, true, true);   // redimensionable, cerrable, maximizable, minimizable
        this.numero = numero;
        Color color = GraficoSolapamiento.colorFase(numero);
        setFrameIcon(GraficoSolapamiento.icono(color, 12));
        rutaEspectro = Configuracion.archivoTrabajo("Spectrum_" + numero + ".txt").toString();
        rutaCanales = Configuracion.archivoTrabajo("Spectrum_" + numero + "_canales.txt").toString();

        JPanel panelMaterial = selectorMaterial.crearPanelMaterial();
        JPanel panelIsotopo = selectorIsotopo.crearPanelIsotopo();
        JPanel panelHyperfino = parameterH.crearPanelHyperfine();
        // Los controles físicos dependen del material (cristal, magnetismo) y del isótopo (energía, masa)
        selectorMaterial.alCambiar(parameterH::setMaterial);
        selectorIsotopo.alCambiar(parameterH::setIsotopo);
        selectorMaterial.alCambiar(m -> actualizarTitulo());
        selectorIsotopo.alCambiar(i -> actualizarTitulo());

        // Empieza vacía: un Spectrum_N.txt de una sesión anterior no corresponde a estos controles
        panelEspectro = new SpectrumPanel(new ArrayList<>(), new ArrayList<>());
        panelEspectro.setColorLinea(color);
        panelEspectro.setMinimumSize(new Dimension(200, 120));
        ButtonGroup grupoVista = new ButtonGroup();
        grupoVista.add(vistaPlegado);
        grupoVista.add(vistaCanal);
        vistaPlegado.setToolTipText("Intensidad frente a velocidad: los canales con la misma velocidad se suman");
        vistaCanal.setToolTipText("Intensidad en cada canal, tal como la registra el multicanal en un periodo");
        vistaPlegado.addActionListener(e -> mostrarEspectro());
        vistaCanal.addActionListener(e -> mostrarEspectro());
        barraVista.add(new JLabel("Vista:"));
        barraVista.add(vistaPlegado);
        barraVista.add(vistaCanal);
        barraVista.add(lblOnda);
        barraVista.setVisible(false);
        JPanel zonaEspectro = new JPanel(new BorderLayout());
        zonaEspectro.add(barraVista, BorderLayout.NORTH);
        zonaEspectro.add(panelEspectro, BorderLayout.CENTER);
        zonaEspectro.setMinimumSize(new Dimension(200, 120));

        botonGenerar.addActionListener(e -> generar());

        JButton botonInteractivo = new JButton("Interactive");
        botonInteractivo.setToolTipText("Abre la ventana interactiva con el modo de controles y los valores del último espectro generado");
        botonInteractivo.addActionListener(e -> abrirInteractivo());

        JButton botonAjustar = new JButton("Ajustar isótopo");
        botonAjustar.setAlignmentX(JButton.CENTER_ALIGNMENT);
        botonAjustar.setToolTipText("Selecciona el isótopo Mössbauer que corresponde al material");
        botonAjustar.addActionListener(e -> ajustarIsotopo());

        JButton botonGuardar = new JButton("Guardar Datos");
        botonGuardar.addActionListener(e -> guardar());

        // Material e isótopo a la izquierda, con el panel «Muestra» debajo
        JPanel panelMatIso = new JPanel();
        panelMatIso.setLayout(new BoxLayout(panelMatIso, BoxLayout.Y_AXIS));
        panelMatIso.add(panelMaterial);
        panelMatIso.add(Box.createRigidArea(new Dimension(0, 10)));
        panelMatIso.add(panelIsotopo);
        panelMatIso.add(Box.createRigidArea(new Dimension(0, 10)));
        panelMatIso.add(botonAjustar);
        panelMatIso.add(Box.createRigidArea(new Dimension(0, 10)));
        // Espesor e inclinación de la muestra: fijos aquí, valen para los dos modos de controles
        panelMatIso.add(parameterH.crearPanelMuestra());
        // Eje X: intervalo y canales o transductor, según el modo; también lo usa Interactive
        panelMatIso.add(parameterH.crearPanelVelocidad());

        // Material/Isótopo a la izquierda, parámetros a la derecha
        JPanel panelSelectores = new JPanel();
        panelSelectores.setLayout(new BoxLayout(panelSelectores, BoxLayout.X_AXIS));
        panelSelectores.add(Box.createRigidArea(new Dimension(10, 0)));
        panelSelectores.add(panelMatIso);
        panelSelectores.add(Box.createRigidArea(new Dimension(20, 0)));
        panelSelectores.add(panelHyperfino);
        panelSelectores.add(Box.createRigidArea(new Dimension(10, 0)));

        JPanel panelBoton = new JPanel(new FlowLayout(FlowLayout.CENTER));
        panelBoton.add(botonGenerar);
        panelBoton.add(botonInteractivo);
        panelBoton.add(botonGuardar);

        JPanel panelInferior = new JPanel(new BorderLayout());
        panelInferior.add(panelSelectores, BorderLayout.CENTER);
        panelInferior.add(panelBoton, BorderLayout.SOUTH);

        // Espectro arriba y controles abajo. Al cambiar el tamaño de la ventana la diferencia se reparte
        // a medias; si queda pequeña (p. ej. en mosaico), los controles se desplazan
        JScrollPane scrollControles = new JScrollPane(panelInferior);
        scrollControles.setBorder(BorderFactory.createEmptyBorder());
        scrollControles.getVerticalScrollBar().setUnitIncrement(16);
        JSplitPane division = new JSplitPane(JSplitPane.VERTICAL_SPLIT, zonaEspectro, scrollControles);
        division.setResizeWeight(0.5);
        division.setBorder(BorderFactory.createEmptyBorder());
        add(division);

        actualizarTitulo();
        pack();
    }

    public int getNumero() { return numero; }

    // Fase del último espectro generado, o null si aún no se generó ninguno
    public ParametrosFase getUltimaFase() { return ultimaFase; }

    // Espectro plegado (velocidad) o por canal, según la vista elegida
    private void mostrarEspectro() {
        if (hayCanales && vistaCanal.isSelected()) {
            panelEspectro.actualizarDesdeArchivo(rutaCanales, 0, 2);
            panelEspectro.setEjeX("Canal", "%.0f");
        } else {
            panelEspectro.actualizarDesdeArchivo(rutaEspectro);
            panelEspectro.setEjeX("Velocidad (mm/s)", "%.2f");
        }
    }

    private void actualizarTitulo() {
        String material = selectorMaterial.getMaterialSeleccionado();
        String isotopo = selectorIsotopo.getIsotopoSeleccionado();
        setTitle("#" + numero + " · " + (material == null ? "?" : material) + " / " + (isotopo == null ? "?" : isotopo)
                + (ultimaFase == null ? " (sin espectro)" : ""));
    }

    private void generar() {
        if (!botonGenerar.isEnabled()) return;  // ya se está generando
        String material = selectorMaterial.getMaterialSeleccionado();
        String isotopo = selectorIsotopo.getIsotopoSeleccionado();

        if (material == null || isotopo == null) {
            JOptionPane.showMessageDialog(this, "Seleccione material e isótopo primero.");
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
        mdSpy.setVelocidades(parameterH.getVelocidadMin(), parameterH.getVelocidadMax());
        mdSpy.setCanales(parameterH.getCanales());
        String onda = parameterH.getOnda();
        mdSpy.setOnda(onda, rutaCanales);
        // Se copian ahora: el usuario puede cambiar los controles mientras se calcula
        ParametrosFase fase = ParametrosFase.desde(numero, material, isotopo, parameterH);
        String descripcionOnda = parameterH.descripcionVelocidad();
        List<String> argumentosInteractivo = argumentosInteractivo(material, isotopo);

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
                    hayCanales = !onda.equals("lineal");
                    lblOnda.setText("  Onda " + descripcionOnda);
                    barraVista.setVisible(hayCanales);
                    mostrarEspectro();
                    ultimaFase = fase;
                    ultimoInteractivo = argumentosInteractivo;
                    actualizarTitulo();
                } catch (Exception ex) {
                    Throwable causa = ex instanceof ExecutionException && ex.getCause() != null ? ex.getCause() : ex;
                    JOptionPane.showMessageDialog(VentanaSimulacion.this,
                        "Error al generar el espectro:\n" + causa.getMessage(),
                        "Error", JOptionPane.ERROR_MESSAGE);
                } finally {
                    botonGenerar.setEnabled(true);
                    botonGenerar.setText("Generar espectro");
                }
            }
        }.execute();
    }

    private void abrirInteractivo() {
        // Los del último espectro generado; si aún no se generó ninguno, los controles actuales.
        // Se copian ahora: el usuario puede cambiarlos mientras la ventana sigue abierta
        List<String> argumentos = ultimoInteractivo;
        if (argumentos == null) {
            String material = selectorMaterial.getMaterialSeleccionado();
            String isotopo = selectorIsotopo.getIsotopoSeleccionado();
            if (material == null || isotopo == null) {
                JOptionPane.showMessageDialog(this, "Seleccione material e isótopo primero.");
                return;
            }
            argumentos = argumentosInteractivo(material, isotopo);
        }
        List<String> argumentosVentana = argumentos;

        // Esperamos al proceso fuera del EDT para no congelar la interfaz
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                new EjecutarInteractivo().run(argumentosVentana);
                return null;
            }

            @Override
            protected void done() {
                try {
                    get();
                } catch (Exception ex) {
                    Throwable causa = ex instanceof ExecutionException && ex.getCause() != null ? ex.getCause() : ex;
                    JOptionPane.showMessageDialog(VentanaSimulacion.this,
                        "Error en el modo interactivo:\n" + causa.getMessage(),
                        "Error", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    // Argumentos de "moss_engine interactivo": material, isótopo, intervalo de velocidades
    // (con "=" para que argparse no tome un valor negativo por una opción) y controles del modo actual
    private List<String> argumentosInteractivo(String material, String isotopo) {
        List<String> argumentos = new ArrayList<>(List.of(material, isotopo,
                "--velocidad-min=" + parameterH.getVelocidadMin(),
                "--velocidad-max=" + parameterH.getVelocidadMax()));
        argumentos.addAll(parameterH.argumentosInteractivo());
        return argumentos;
    }

    // Pone en el selector el isótopo Mössbauer que corresponde al material elegido
    private void ajustarIsotopo() {
        String material = selectorMaterial.getMaterialSeleccionado();
        if (material == null) {
            JOptionPane.showMessageDialog(this, "Seleccione un material primero.");
            return;
        }
        if (!selectorMaterial.hayTablaIsotopos()) {
            JOptionPane.showMessageDialog(this,
                "No se encontró " + Configuracion.archivo("MaterialIsotopo.txt") + ".",
                "Ajustar isótopo", JOptionPane.ERROR_MESSAGE);
            return;
        }
        String isotopo = selectorMaterial.getIsotopoDelMaterial(material);
        if (isotopo == null) {
            JOptionPane.showMessageDialog(this,
                "El material " + material + " no tiene un isótopo Mössbauer en la biblioteca de Nexus.\n"
                + "Su espectro no tendrá absorción resonante y los parámetros hiperfinos no tendrán efecto.",
                "Ajustar isótopo", JOptionPane.WARNING_MESSAGE);
        } else if (isotopo.equals(selectorIsotopo.getIsotopoSeleccionado())) {
            JOptionPane.showMessageDialog(this,
                "El isótopo " + isotopo + " ya es el que corresponde a " + material + ".",
                "Ajustar isótopo", JOptionPane.INFORMATION_MESSAGE);
        } else if (!selectorIsotopo.setIsotopoSeleccionado(isotopo)) {
            JOptionPane.showMessageDialog(this,
                "El isótopo " + isotopo + " de " + material + " no está en la lista de isótopos.",
                "Ajustar isótopo", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void guardar() {
        // Se guarda lo que se ve: el espectro plegado o el de cada canal
        File archivoOrigen = new File(hayCanales && vistaCanal.isSelected() ? rutaCanales : rutaEspectro);
        if (ultimaFase == null || !archivoOrigen.exists()) {
            JOptionPane.showMessageDialog(this,
                "No hay ningún espectro generado para guardar. Por favor genere uno primero.",
                "Archivo no encontrado", JOptionPane.WARNING_MESSAGE);
            return;
        }

        JFileChooser fileChooser = new JFileChooser();
        fileChooser.setDialogTitle("Guardar Espectro Mössbauer");
        if (fileChooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File fileToSave = fileChooser.getSelectedFile();
        String rutaDestino = fileToSave.getAbsolutePath();

        // Asegurar que tenga la extensión .txt o .csv
        if (!rutaDestino.toLowerCase().endsWith(".txt") && !rutaDestino.toLowerCase().endsWith(".csv")) {
            rutaDestino += ".txt";
            fileToSave = new File(rutaDestino);
        }

        try {
            Files.copy(archivoOrigen.toPath(), fileToSave.toPath(), StandardCopyOption.REPLACE_EXISTING);
            JOptionPane.showMessageDialog(this, "Espectro guardado exitosamente en:\n" + rutaDestino);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this,
                "Ocurrió un error al guardar: " + ex.getMessage(),
                "Error de I/O", JOptionPane.ERROR_MESSAGE);
        }
    }
}
