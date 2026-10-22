package com.mycompany.interactive_moss.Python_Scripts;

import javax.swing.*;
import javax.swing.event.ChangeEvent;
import javax.swing.event.ChangeListener;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

public class HyperfineParameter {
    private JSlider sliderMagneticField;
    private JSlider sliderMagneticTheta;
    private JSlider sliderIsomerShift;
    private JSlider sliderQuadrupole;
    private JSlider sliderQuadrupoleAlpha;
    private JSlider sliderQuadrupoleBeta;
    private JSlider sliderQuadrupoleGamma;
    private JSlider sliderQuadrupoleAsymmetry;
    private JSlider sliderBroadening;
    private JSlider sliderLambMoessbauer;
    private JCheckBox checkIsotropic;

    // Modo de controles: los de Nexus en bruto (campo magnético y Lamb-Mössbauer)
    // o los físicos (temperatura, cristal y campo externo)
    private final ControlesFisicos fisicos = new ControlesFisicos();
    // Espesor e inclinación de la muestra: comunes a los dos modos (su panel va en la columna izquierda)
    private final ControlesMuestra muestra = new ControlesMuestra();
    // Eje X: intervalo y canales (Nexus) o transductor con su forma de onda (físicos)
    private final ControlesVelocidad velocidad = new ControlesVelocidad();
    private boolean modoFisico = false;
    private JPanel zonaModo;
    private JPanel panelNexus;
    private JPanel panelFisico;
    private JButton btnModo;
    private JToggleButton btnAreas;
    // Controles de Nexus que en modo físico sustituyen las áreas de los picos
    private JPanel panelAngulosCuadrupolo;
    private JPanel checkPanel;

    public JPanel crearPanelHyperfine() {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createTitledBorder("Parámetros Hiperfinos"));
        
        // --- NUEVO: Botón para entrada manual ---
        JButton btnSetHF = new JButton("Set HF (Manual)");
        btnSetHF.setAlignmentX(Component.CENTER_ALIGNMENT);
        btnSetHF.addActionListener(e -> mostrarDialogoSetHF(panel));
        
        btnModo = new JButton("Controles físicos");
        btnModo.setToolTipText("Cambia entre los parámetros de Nexus en bruto y los controles físicos (temperatura, cristal, campo externo)");
        btnModo.addActionListener(e -> cambiarModo());

        JPanel panelBoton = new JPanel(new FlowLayout(FlowLayout.CENTER));
        panelBoton.add(btnSetHF);
        panelBoton.add(btnModo);
        panel.add(panelBoton);

        panelFisico = fisicos.crearPanel();
        // Áreas de los picos (como en Recoil): solo en modo físico
        btnAreas = fisicos.crearBotonAreas();
        btnAreas.setVisible(false);
        panelBoton.add(btnAreas);

        // Zona que cambia según el modo; el resto de sliders es común a los dos
        panelNexus = new JPanel();
        panelNexus.setLayout(new BoxLayout(panelNexus, BoxLayout.Y_AXIS));

        // Campo magnético (T) - Enteros de 0 a 60 T
        sliderMagneticField = crearFilaSlider("Campo magnético", 0, 55, 10, 1, "T", panelNexus);

        // Lamb-Mössbauer - De 0.00 a 1.00
        sliderLambMoessbauer = crearFilaSlider("Lamb-Mössbauer", 0, 100, 75, 100, "", panelNexus);

        // Ángulo del campo con el haz, de 0 a 180° (Divisor 10 -> Pasos de 0.1°); solo cuenta sin "Isotrópico".
        // Es el equivalente de la razón A2/A3 de los controles físicos.
        sliderMagneticTheta = crearFilaSlider("Campo θ", 0, 1800, 0, 10, "°", panelNexus);
        sliderMagneticTheta.setToolTipText("Ángulo del campo magnético con el haz; solo cuenta si no es isotrópico");
        sliderMagneticTheta.addChangeListener(e -> actualizarAnguloCampo());
        fisicos.setAlCambiar(this::actualizarAnguloCampo);

        zonaModo = new JPanel(new BorderLayout());
        zonaModo.add(panelNexus, BorderLayout.CENTER);
        panel.add(zonaModo);
        
        // Isomer shift (mm/s) - De -1.00 a 2.00 mm/s (Divisor 100 -> Pasos de 0.01)
        sliderIsomerShift = crearFilaSlider("Isomer shift", -100, 200, 0, 100, "mm/s", panel);
        
        // Quadrupole (mm/s) - De 0.00 a 4.00 mm/s (Divisor 100 -> Pasos de 0.01)
        sliderQuadrupole = crearFilaSlider("Quadrupole", 0, 400, 80, 100, "mm/s", panel);
        
        // Ángulos de Euler del cuadrupolo en grados, que es lo que espera Nexus (Divisor 10 -> Pasos de 0.1°)
        // α y γ de 0 a 360°, β de 0 a 180°, igual que en la ventana interactiva.
        // En modo físico se ocultan: la orientación sale de las áreas de los picos.
        panelAngulosCuadrupolo = new JPanel();
        panelAngulosCuadrupolo.setLayout(new BoxLayout(panelAngulosCuadrupolo, BoxLayout.Y_AXIS));
        sliderQuadrupoleAlpha = crearFilaSlider("Quadrupole α", 0, 3600, 0, 10, "°", panelAngulosCuadrupolo);
        sliderQuadrupoleBeta = crearFilaSlider("Quadrupole β", 0, 1800, 0, 10, "°", panelAngulosCuadrupolo);
        sliderQuadrupoleGamma = crearFilaSlider("Quadrupole γ", 0, 3600, 0, 10, "°", panelAngulosCuadrupolo);
        panel.add(panelAngulosCuadrupolo);
        
        // Asimetría (η) - De 0.00 a 1.00
        sliderQuadrupoleAsymmetry = crearFilaSlider("Asimetría (η)", 0, 100, 0, 100, "", panel);
        
        // Broadening (mm/s) - De 0.10 a 1.00 mm/s (Divisor 100 -> Pasos de 0.01)
        sliderBroadening = crearFilaSlider("Broadening", 100, 500, 100, 100, "mm/s", panel);

        checkIsotropic = new JCheckBox("Isotrópico", true);
        
        checkPanel = new JPanel(new FlowLayout(FlowLayout.LEFT));
        checkPanel.add(checkIsotropic);
        panel.add(checkPanel);

        return panel;
    }

    // Panel «Muestra» (espesor, inclinación y ángulo campo–muestra), igual en los dos modos
    public JPanel crearPanelMuestra() {
        JPanel panel = muestra.crearPanel();
        muestra.setAlCambiar(() -> {
            fisicos.setAnguloMuestra(muestra.getAngulo());  // también actualiza el ángulo campo–muestra
            actualizarAnguloCampo();
        });
        actualizarAnguloCampo();
        return panel;
    }

    // Panel «Velocidad», que cambia con el modo de controles (va en la columna izquierda)
    public JPanel crearPanelVelocidad() {
        JPanel panel = velocidad.crearPanel();
        velocidad.setModoFisico(modoFisico);
        return panel;
    }

    // Ángulo entre el campo y la muestra: el campo es el externo en modo físico y el de Nexus en el otro
    private void actualizarAnguloCampo() {
        if (sliderMagneticTheta == null) return;  // el panel aún no existe
        muestra.mostrarAnguloCampo(modoFisico ? fisicos.getAnguloCampoExterno() : sliderMagneticTheta.getValue() / 10.0);
    }

    private JSlider crearFilaSlider(String nombre, int min, int max, int value, int divisor, String unidad, JPanel parent) {
        JPanel fila = new JPanel(new BorderLayout(10, 0));
        fila.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));

        JLabel lblNombre = new JLabel(nombre + ":");
        lblNombre.setPreferredSize(new Dimension(130, 20));

        JSlider slider = new JSlider(min, max, value);
        
        double valorInicial = value / (double) divisor;
        JLabel lblValor = new JLabel(String.format("%.2f %s", valorInicial, unidad));
        lblValor.setPreferredSize(new Dimension(80, 20));

        slider.addChangeListener(new ChangeListener() {
            @Override
            public void stateChanged(ChangeEvent e) {
                double val = slider.getValue() / (double) divisor;
                lblValor.setText(String.format("%.2f %s", val, unidad));
            }
        });

        fila.add(lblNombre, BorderLayout.WEST);
        fila.add(slider, BorderLayout.CENTER);
        fila.add(lblValor, BorderLayout.EAST);

        parent.add(fila);
        return slider;
    }

    // Muestra los controles del otro modo; el panel cambia de alto y la ventana se reajusta.
    // En modo físico, "Isotrópico" y los ángulos del cuadrupolo dejan su sitio a las áreas de los picos.
    private void cambiarModo() {
        modoFisico = !modoFisico;
        zonaModo.removeAll();
        zonaModo.add(modoFisico ? panelFisico : panelNexus, BorderLayout.CENTER);
        btnModo.setText(modoFisico ? "Controles de Nexus" : "Controles físicos");
        btnAreas.setVisible(modoFisico);
        panelAngulosCuadrupolo.setVisible(!modoFisico);
        checkPanel.setVisible(!modoFisico);
        velocidad.setModoFisico(modoFisico);
        actualizarAnguloCampo();
        zonaModo.revalidate();
        zonaModo.repaint();
    }

    /**
     * Argumentos con que arranca la ventana interactiva (moss_engine interactivo): el modo de
     * controles actual y sus valores en bruto. En modo físico la ventana hace los mismos cálculos
     * que ControlesFisicos, así que el isomer shift va sin el Doppler de segundo orden y el espesor
     * sin la inclinación. QS Sigma a 0: un solo sitio, como en "Generar espectro".
     */
    public List<String> argumentosInteractivo() {
        List<String> argumentos = new ArrayList<>(List.of(
                "--modo=" + (modoFisico ? "fisico" : "nexus"),
                "--isomer-shift=" + sliderIsomerShift.getValue() / 100.0,
                "--cuadrupolo=" + getQuadrupole(),
                "--qs-sigma=0",
                "--cuadrupolo-asimetria=" + getQuadrupoleAsymmetry(),
                "--ensanchamiento=" + getBroadening(),
                "--espesor=" + muestra.getEspesorNm(),
                "--angulo-muestra=" + muestra.getAngulo()));
        if (modoFisico) {
            argumentos.addAll(fisicos.argumentosInteractivo());
        } else {
            argumentos.addAll(List.of(
                    "--campo-magnetico=" + getMagneticField(),
                    "--campo-theta=" + getMagneticTheta(),
                    "--cuadrupolo-alpha=" + getQuadrupoleAlpha(),
                    "--cuadrupolo-beta=" + getQuadrupoleBeta(),
                    "--cuadrupolo-gamma=" + getQuadrupoleGamma(),
                    "--lamb-moessbauer=" + getLambMoessbauer()));
            if (getIsotropic()) {
                argumentos.add("--isotropico");
            }
        }
        return argumentos;
    }

    // Modo de controles para la leyenda del solapamiento: "Nexus" o "Físico, 300 K"
    public String descripcionModo() {
        return modoFisico ? String.format("Físico, %.0f K", fisicos.getTemperatura()) : "Nexus";
    }

    // Eje X del espectro (del panel «Velocidad»)
    public double getVelocidadMin() { return velocidad.getVelocidadMin(); }
    public double getVelocidadMax() { return velocidad.getVelocidadMax(); }
    public int getCanales() { return velocidad.getCanales(); }
    public String getOnda() { return velocidad.getOnda(); }
    public String descripcionVelocidad() { return velocidad.descripcion(); }

    // Material e isótopo elegidos: los controles físicos los necesitan para sus cálculos
    public void setMaterial(String material) { fisicos.setMaterial(material); }
    public void setIsotopo(String isotopo) { fisicos.setIsotopo(isotopo); }

    // Un valor del diálogo manual: el slider que modifica y su divisor (slider = valor × divisor)
    private record EntradaManual(String etiqueta, JSlider slider, int divisor, JTextField campo) {
        EntradaManual(String etiqueta, JSlider slider, int divisor) {
            this(etiqueta, slider, divisor, new JTextField(formatear(slider.getValue() / (double) divisor)));
        }

        double minimo() { return slider.getMinimum() / (double) divisor; }
        double maximo() { return slider.getMaximum() / (double) divisor; }
    }

    private static String formatear(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private void mostrarDialogoSetHF(JPanel parent) {
        // En modo físico se piden la temperatura y el campo externo en lugar del campo y Lamb-Mössbauer de Nexus
        List<EntradaManual> entradas = new ArrayList<>();
        if (modoFisico) {
            entradas.add(new EntradaManual("Temperatura (K):", fisicos.sliderTemperatura(), 1));
            entradas.add(new EntradaManual("Campo externo (T):", fisicos.sliderCampoExterno(), 10));
            entradas.add(new EntradaManual("Ángulo campo ext. (°):", fisicos.sliderAnguloCampo(), 10));
        } else {
            entradas.add(new EntradaManual("Magnetic Field (T):", sliderMagneticField, 1));
            entradas.add(new EntradaManual("Lamb-Mössbauer:", sliderLambMoessbauer, 100));
            entradas.add(new EntradaManual("Campo θ (°):", sliderMagneticTheta, 10));
        }
        entradas.add(new EntradaManual("Espesor (µm):", muestra.sliderEspesor(), 10));
        entradas.add(new EntradaManual("Ángulo muestra (°):", muestra.sliderAngulo(), 10));
        entradas.add(new EntradaManual("Isomer Shift (mm/s):", sliderIsomerShift, 100));
        entradas.add(new EntradaManual("Quadrupole (mm/s):", sliderQuadrupole, 100));
        entradas.add(new EntradaManual("Broadening (mm/s):", sliderBroadening, 100));

        // Formulario ordenado (filas x 2 columnas); el rango permitido va en el tooltip
        JPanel panelEntrada = new JPanel(new GridLayout(0, 2, 10, 10));
        for (EntradaManual e : entradas) {
            panelEntrada.add(new JLabel(e.etiqueta()));
            e.campo().setToolTipText("De " + formatear(e.minimo()) + " a " + formatear(e.maximo()));
            panelEntrada.add(e.campo());
        }

        String titulo = modoFisico ? "Ingresar Parámetros Manualmente (controles físicos)" : "Ingresar Parámetros Manualmente";
        while (true) {
            int resultado = JOptionPane.showConfirmDialog(parent, panelEntrada,
                    titulo, JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (resultado != JOptionPane.OK_OPTION) {
                return;
            }

            // Primero se validan todos los valores; si alguno falla no se aplica ninguno
            int[] valores = new int[entradas.size()];
            String error = null;
            for (int i = 0; i < entradas.size() && error == null; i++) {
                EntradaManual e = entradas.get(i);
                try {
                    // Se acepta también la coma decimal
                    double v = Double.parseDouble(e.campo().getText().trim().replace(',', '.'));
                    if (!(v >= e.minimo() && v <= e.maximo())) {
                        error = e.etiqueta() + " debe estar entre " + formatear(e.minimo()) + " y " + formatear(e.maximo()) + ".";
                    }
                    // Redondeo al paso del slider (con (int) 0.29 * 100 quedaba en 28)
                    valores[i] = (int) Math.round(v * e.divisor());
                } catch (NumberFormatException ex) {
                    error = "Error: Ingrese solo valores numéricos válidos en " + e.etiqueta();
                }
            }
            if (error != null) {
                JOptionPane.showMessageDialog(parent, error, "Error de Formato", JOptionPane.ERROR_MESSAGE);
                continue;  // se vuelve a mostrar el formulario con lo que se escribió
            }
            for (int i = 0; i < entradas.size(); i++) {
                entradas.get(i).slider().setValue(valores[i]);
            }
            return;
        }
    }
    
    // --- Getters actualizados para dividir por 100.0 ---
    // En modo físico, campo, Lamb-Mössbauer, isotropía y ángulos salen de ControlesFisicos
    public double getMagneticField() {
        return modoFisico ? fisicos.getCampoEfectivo() : sliderMagneticField.getValue();
    }
    public boolean getIsotropic() {
        return modoFisico ? fisicos.isIsotropico() : checkIsotropic.isSelected();
    }
    // Ángulo del campo respecto al haz (grados)
    public double getMagneticTheta() {
        return modoFisico ? fisicos.getCampoTheta() : sliderMagneticTheta.getValue() / 10.0;
    }
    // En modo físico se suma el desplazamiento Doppler de segundo orden respecto a 300 K
    public double getIsomerShift() {
        double is = sliderIsomerShift.getValue() / 100.0;
        double sod = modoFisico ? fisicos.getCorreccionIsomerShift() : Double.NaN;
        return Double.isNaN(sod) ? is : is + sod;
    }
    public double getQuadrupole() { return sliderQuadrupole.getValue() / 100.0; }
    // Ángulos en grados (los sliders usan divisor 10). En modo físico solo β, el que da la razón A+/A-
    public double getQuadrupoleAlpha() { return modoFisico ? 0.0 : sliderQuadrupoleAlpha.getValue() / 10.0; }
    public double getQuadrupoleBeta() { return modoFisico ? fisicos.getQuadrupoleBeta() : sliderQuadrupoleBeta.getValue() / 10.0; }
    public double getQuadrupoleGamma() { return modoFisico ? 0.0 : sliderQuadrupoleGamma.getValue() / 10.0; }
    // Espesor que atraviesa el haz (nm): el de la muestra entre el coseno de su inclinación
    public double getEspesor() { return muestra.getEspesorEfectivoNm(); }
    public double getQuadrupoleAsymmetry() { return sliderQuadrupoleAsymmetry.getValue() / 100.0; }
    public double getBroadening() { return sliderBroadening.getValue() / 100.0; }
    // En modo físico, Debye; sin datos del isótopo se usa el slider
    public double getLambMoessbauer() {
        double f = modoFisico ? fisicos.getLambMoessbauer() : Double.NaN;
        return Double.isNaN(f) ? sliderLambMoessbauer.getValue() / 100.0 : f;
    }
}