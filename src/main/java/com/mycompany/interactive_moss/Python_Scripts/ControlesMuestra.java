package com.mycompany.interactive_moss.Python_Scripts;

import java.awt.BorderLayout;
import java.awt.Dimension;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSlider;
import javax.swing.JTextField;

/**
 * Panel «Muestra», común a los dos modos de controles: espesor de la muestra y
 * ángulo de su normal con el haz, más una caja que muestra el ángulo entre la
 * normal y el campo magnético (los dos se mueven por separado).
 *
 * Al inclinar la muestra un ángulo ψ, el haz la atraviesa a lo largo de
 * espesor / cos ψ: más absorción y más saturación, que acerca las áreas de las
 * líneas entre sí (A1/A3 baja de 3 hacia 1).
 */
public class ControlesMuestra {
    private JSlider sliderEspesor;
    private JSlider sliderAngulo;
    private JLabel lblEspesorEfectivo;
    private JTextField txtAnguloCampo;
    private Runnable alCambiar = () -> {};

    public JPanel crearPanel() {
        // La columna izquierda reparte la altura sobrante: el panel no crece más de lo que necesita
        JPanel panel = new JPanel() {
            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createTitledBorder("Muestra"));

        // Espesor de 0.1 a 100 µm en pasos de 0.1 µm; por defecto 5 µm, lo que usaba el motor
        sliderEspesor = new JSlider(1, 1000, 50);
        sliderEspesor.setToolTipText("Espesor de la muestra (µm). Más espesor, más saturación: las áreas de las líneas se igualan");
        panel.add(fila("Espesor", sliderEspesor, "µm"));

        // Ángulo de la normal de la muestra con el haz, de 0 a 80° en pasos de 0.1°
        sliderAngulo = new JSlider(0, 800, 0);
        sliderAngulo.setToolTipText("Inclinación de la muestra: ángulo entre su normal y el haz");
        panel.add(fila("Ángulo muestra", sliderAngulo, "°"));

        lblEspesorEfectivo = new JLabel();
        txtAnguloCampo = new JTextField(16);
        txtAnguloCampo.setEditable(false);
        txtAnguloCampo.setToolTipText("Ángulo entre el campo magnético y la normal de la muestra (y con su plano)");
        JPanel filaCampo = new JPanel(new BorderLayout(10, 0));
        filaCampo.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
        JLabel lblCampo = new JLabel("Campo–muestra:");
        lblCampo.setPreferredSize(new Dimension(130, 20));
        filaCampo.add(lblCampo, BorderLayout.WEST);
        filaCampo.add(txtAnguloCampo, BorderLayout.CENTER);
        panel.add(filaCampo);

        JPanel filaEfectivo = new JPanel(new BorderLayout());
        filaEfectivo.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
        filaEfectivo.add(lblEspesorEfectivo, BorderLayout.WEST);
        panel.add(filaEfectivo);

        sliderEspesor.addChangeListener(e -> actualizar());
        sliderAngulo.addChangeListener(e -> actualizar());
        actualizar();
        return panel;
    }

    // Fila nombre / slider / valor con un decimal (los dos sliders usan divisor 10)
    private static JPanel fila(String nombre, JSlider slider, String unidad) {
        JPanel fila = new JPanel(new BorderLayout(10, 0));
        fila.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
        JLabel lblNombre = new JLabel(nombre + ":");
        lblNombre.setPreferredSize(new Dimension(130, 20));
        JLabel lblValor = new JLabel(String.format("%.1f %s", slider.getValue() / 10.0, unidad));
        lblValor.setPreferredSize(new Dimension(80, 20));
        slider.addChangeListener(e -> lblValor.setText(String.format("%.1f %s", slider.getValue() / 10.0, unidad)));
        fila.add(lblNombre, BorderLayout.WEST);
        fila.add(slider, BorderLayout.CENTER);
        fila.add(lblValor, BorderLayout.EAST);
        return fila;
    }

    // Se llama cuando cambia el espesor o el ángulo de la muestra
    public void setAlCambiar(Runnable r) {
        alCambiar = r;
    }

    private void actualizar() {
        if (lblEspesorEfectivo == null) return;
        lblEspesorEfectivo.setText(String.format("Espesor atravesado por el haz: %.1f µm", getEspesorEfectivoNm() / 1000.0));
        alCambiar.run();
    }

    /**
     * Muestra el ángulo entre el campo (dado por su ángulo con el haz, en el mismo plano
     * que la inclinación de la muestra) y la normal de la muestra; entre paréntesis, con su plano.
     */
    public void mostrarAnguloCampo(double anguloCampoHaz) {
        if (txtAnguloCampo == null) return;
        double conNormal = Math.abs(anguloCampoHaz - getAngulo());
        // Con el plano: 90° menos el ángulo agudo con la normal
        double conPlano = 90.0 - Math.min(conNormal, 180.0 - conNormal);
        txtAnguloCampo.setText(String.format("%.1f° con la normal (%.1f° con el plano)", conNormal, conPlano));
    }

    // Sliders que también se pueden fijar desde el diálogo "Set HF (Manual)" (divisor 10)
    JSlider sliderEspesor() { return sliderEspesor; }
    JSlider sliderAngulo() { return sliderAngulo; }

    public double getEspesorNm() { return sliderEspesor.getValue() * 100.0; }
    public double getAngulo() { return sliderAngulo.getValue() / 10.0; }

    // Lo que atraviesa el haz con la muestra inclinada: espesor / cos ψ
    public double getEspesorEfectivoNm() {
        return getEspesorNm() / Math.cos(Math.toRadians(getAngulo()));
    }
}
