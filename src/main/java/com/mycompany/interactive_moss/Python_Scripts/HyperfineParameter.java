package com.mycompany.interactive_moss.Python_Scripts;

import javax.swing.*;
import javax.swing.event.ChangeEvent;
import javax.swing.event.ChangeListener;
import java.awt.*;

public class HyperfineParameter {
    private JSlider sliderMagneticField;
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
    private boolean modoFisico = false;
    private JPanel zonaModo;
    private JPanel panelNexus;
    private JPanel panelFisico;
    private JButton btnModo;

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

        // Zona que cambia según el modo; el resto de sliders es común a los dos
        panelNexus = new JPanel();
        panelNexus.setLayout(new BoxLayout(panelNexus, BoxLayout.Y_AXIS));

        // Campo magnético (T) - Enteros de 0 a 60 T
        sliderMagneticField = crearFilaSlider("Campo magnético", 0, 55, 10, 1, "T", panelNexus);

        // Lamb-Mössbauer - De 0.00 a 1.00
        sliderLambMoessbauer = crearFilaSlider("Lamb-Mössbauer", 0, 100, 75, 100, "", panelNexus);

        panelFisico = fisicos.crearPanel();
        fisicos.setAlCambiar(this::actualizarIsotropico);

        zonaModo = new JPanel(new BorderLayout());
        zonaModo.add(panelNexus, BorderLayout.CENTER);
        panel.add(zonaModo);
        
        // Isomer shift (mm/s) - De -1.00 a 2.00 mm/s (Divisor 100 -> Pasos de 0.01)
        sliderIsomerShift = crearFilaSlider("Isomer shift", -100, 200, 0, 100, "mm/s", panel);
        
        // Quadrupole (mm/s) - De 0.00 a 4.00 mm/s (Divisor 100 -> Pasos de 0.01)
        sliderQuadrupole = crearFilaSlider("Quadrupole", 0, 400, 80, 100, "mm/s", panel);
        
        // Ángulos de Euler del cuadrupolo en grados, que es lo que espera Nexus (Divisor 10 -> Pasos de 0.1°)
        // α y γ de 0 a 360°, β de 0 a 180°, igual que en la ventana interactiva
        sliderQuadrupoleAlpha = crearFilaSlider("Quadrupole α", 0, 3600, 0, 10, "°", panel);
        sliderQuadrupoleBeta = crearFilaSlider("Quadrupole β", 0, 1800, 0, 10, "°", panel);
        sliderQuadrupoleGamma = crearFilaSlider("Quadrupole γ", 0, 3600, 0, 10, "°", panel);
        
        // Asimetría (η) - De 0.00 a 1.00
        sliderQuadrupoleAsymmetry = crearFilaSlider("Asimetría (η)", 0, 100, 0, 100, "", panel);
        
        // Broadening (mm/s) - De 0.10 a 1.00 mm/s (Divisor 100 -> Pasos de 0.01)
        sliderBroadening = crearFilaSlider("Broadening", 100, 500, 100, 100, "mm/s", panel);

        checkIsotropic = new JCheckBox("Isotrópico", true);
        
        JPanel checkPanel = new JPanel(new FlowLayout(FlowLayout.LEFT));
        checkPanel.add(checkIsotropic);
        panel.add(checkPanel);

        return panel;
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

    // Muestra los controles del otro modo; el panel cambia de alto y la ventana se reajusta
    private void cambiarModo() {
        modoFisico = !modoFisico;
        zonaModo.removeAll();
        zonaModo.add(modoFisico ? panelFisico : panelNexus, BorderLayout.CENTER);
        btnModo.setText(modoFisico ? "Controles de Nexus" : "Controles físicos");
        actualizarIsotropico();
        zonaModo.revalidate();
        zonaModo.repaint();
    }

    // Con un campo externo que orienta la muestra, el sitio deja de ser isotrópico
    private void actualizarIsotropico() {
        if (checkIsotropic == null) return;
        boolean forzado = modoFisico && fisicos.isOrientado();
        checkIsotropic.setEnabled(!forzado);
        checkIsotropic.setToolTipText(forzado ? "El campo externo orienta la muestra: no isotrópico" : null);
    }

    // Material e isótopo elegidos: los controles físicos los necesitan para sus cálculos
    public void setMaterial(String material) { fisicos.setMaterial(material); }
    public void setIsotopo(String isotopo) { fisicos.setIsotopo(isotopo); }

    private void mostrarDialogoSetHF(JPanel parent) {
        // Usamos un GridLayout para que quede como un formulario ordenado (filas x 2 columnas)
        JPanel panelEntrada = new JPanel(new GridLayout(0, 2, 10, 10));

        // Creamos los campos de texto inicializados con los valores actuales (usando tus propios getters)
        JTextField txtMagField = new JTextField(String.valueOf(getMagneticField()));
        JTextField txtIsomer = new JTextField(String.valueOf(getIsomerShift()));
        JTextField txtQuad = new JTextField(String.valueOf(getQuadrupole()));
        JTextField txtBroad = new JTextField(String.valueOf(getBroadening()));
        JTextField txtLamb = new JTextField(String.valueOf(getLambMoessbauer()));

        // Añadimos etiquetas y campos al panel
        panelEntrada.add(new JLabel("Magnetic Field (T):")); panelEntrada.add(txtMagField);
        panelEntrada.add(new JLabel("Isomer Shift (mm/s):")); panelEntrada.add(txtIsomer);
        panelEntrada.add(new JLabel("Quadrupole (mm/s):")); panelEntrada.add(txtQuad);
        panelEntrada.add(new JLabel("Broadening (mm/s):")); panelEntrada.add(txtBroad);
        panelEntrada.add(new JLabel("Lamb-Mössbauer:")); panelEntrada.add(txtLamb);

        // Mostramos el diálogo
        int resultado = JOptionPane.showConfirmDialog(parent, panelEntrada, 
                "Ingresar Parámetros Manualmente", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);

        if (resultado == JOptionPane.OK_OPTION) {
            try {
                // Parsea los textos a Double y los ajusta a la escala entera de los sliders
                
                // Campo magnético (divisor 1)
                double magVal = Double.parseDouble(txtMagField.getText());
                sliderMagneticField.setValue((int) magVal);
                
                // Los demás usan divisor 100 (multiplicamos por 100 para pasarlo al slider)
                double isoVal = Double.parseDouble(txtIsomer.getText());
                sliderIsomerShift.setValue((int) (isoVal * 100));
                
                double quadVal = Double.parseDouble(txtQuad.getText());
                sliderQuadrupole.setValue((int) (quadVal * 100));
                
                double broadVal = Double.parseDouble(txtBroad.getText());
                sliderBroadening.setValue((int) (broadVal * 100));
                
                double lambVal = Double.parseDouble(txtLamb.getText());
                sliderLambMoessbauer.setValue((int) (lambVal * 100));
                
                // Nota: Puedes agregar los ángulos y asimetría aquí siguiendo la misma lógica
                
            } catch (NumberFormatException ex) {
                // Protección por si el usuario teclea letras o comas en lugar de puntos
                JOptionPane.showMessageDialog(parent, 
                    "Error: Ingrese solo valores numéricos válidos (use punto para decimales).", 
                    "Error de Formato", JOptionPane.ERROR_MESSAGE);
            }
        }
    }
    
    // --- Getters actualizados para dividir por 100.0 ---
    // En modo físico, campo, Lamb-Mössbauer, isotropía y ángulo salen de ControlesFisicos
    public double getMagneticField() {
        return modoFisico ? fisicos.getCampoEfectivo() : sliderMagneticField.getValue();
    }
    public boolean getIsotropic() {
        return modoFisico && fisicos.isOrientado() ? false : checkIsotropic.isSelected();
    }
    // Ángulo del campo respecto al haz (grados); en modo Nexus se mantiene el de siempre (0°)
    public double getMagneticTheta() {
        return modoFisico && fisicos.isOrientado() ? fisicos.getCampoTheta() : 0.0;
    }
    // En modo físico se suma el desplazamiento Doppler de segundo orden respecto a 300 K
    public double getIsomerShift() {
        double is = sliderIsomerShift.getValue() / 100.0;
        double sod = modoFisico ? fisicos.getCorreccionIsomerShift() : Double.NaN;
        return Double.isNaN(sod) ? is : is + sod;
    }
    public double getQuadrupole() { return sliderQuadrupole.getValue() / 100.0; }
    // Ángulos en grados (los sliders usan divisor 10)
    public double getQuadrupoleAlpha() { return sliderQuadrupoleAlpha.getValue() / 10.0; }
    public double getQuadrupoleBeta() { return sliderQuadrupoleBeta.getValue() / 10.0; }
    public double getQuadrupoleGamma() { return sliderQuadrupoleGamma.getValue() / 10.0; }
    public double getQuadrupoleAsymmetry() { return sliderQuadrupoleAsymmetry.getValue() / 100.0; }
    public double getBroadening() { return sliderBroadening.getValue() / 100.0; }
    // En modo físico, Debye; sin datos del isótopo se usa el slider
    public double getLambMoessbauer() {
        double f = modoFisico ? fisicos.getLambMoessbauer() : Double.NaN;
        return Double.isNaN(f) ? sliderLambMoessbauer.getValue() / 100.0 : f;
    }
}