package com.mycompany.interactive_moss.Python_Scripts;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSlider;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;

/**
 * Panel «Velocidad» de una ventana de simulación (eje X del espectro).
 *
 * - Controles de Nexus: el intervalo de velocidades y el número de canales, una velocidad por canal.
 * - Controles físicos: el transductor como en el laboratorio. Forma de onda, frecuencia y amplitud
 *   del desplazamiento; de ahí sale la velocidad máxima, y la forma de onda decide qué velocidad
 *   corresponde a cada canal del multicanal (lo calcula "moss_engine espectro --onda").
 */
public class ControlesVelocidad {
    // Forma de onda de la velocidad del transductor y relación v_max = factor · A · f
    public enum Onda {
        TRIANGULAR("Triangular (aceleración constante)", "triangular", 8.0),
        SINUSOIDAL("Sinusoidal", "sinusoidal", 2.0 * Math.PI),
        CUADRADA("Cuadrada (velocidad constante por pasos)", "cuadrada", 4.0);

        final String texto;
        final String codigo;   // valor de --onda en el motor
        final double factor;   // triangular: x pasa de -A a A en T/4 con v lineal; sinusoidal: 2πAf; cuadrada: 2A en T/2

        Onda(String texto, String codigo, double factor) {
            this.texto = texto;
            this.codigo = codigo;
            this.factor = factor;
        }

        @Override public String toString() { return texto; }
    }

    private static final Integer[] CANALES = {128, 256, 512, 1024, 2048};
    private static final String NEXUS = "nexus", FISICO = "fisico";

    private boolean modoFisico = false;
    private JPanel tarjetas;
    private JSpinner spinnerMinimo;
    private JSpinner spinnerMaximo;
    private JComboBox<Onda> comboOnda;
    private JSlider sliderFrecuencia;
    private JSlider sliderAmplitud;
    private JComboBox<Integer> comboCanales;
    private JLabel lblInfo;

    public JPanel crearPanel() {
        // La columna izquierda reparte la altura sobrante: el panel no crece más de lo que necesita
        JPanel panel = new JPanel() {
            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createTitledBorder("Velocidad"));

        // Controles de Nexus: intervalo de -100 a 100 mm/s en pasos de 0.5
        JPanel nexus = new JPanel();
        nexus.setLayout(new BoxLayout(nexus, BoxLayout.Y_AXIS));
        spinnerMinimo = new JSpinner(new SpinnerNumberModel(-10.0, -100.0, 100.0, 0.5));
        spinnerMaximo = new JSpinner(new SpinnerNumberModel(10.0, -100.0, 100.0, 0.5));
        spinnerMinimo.setToolTipText("Velocidad del primer canal (mm/s)");
        spinnerMaximo.setToolTipText("Velocidad del último canal (mm/s)");
        // La mínima siempre por debajo de la máxima
        spinnerMinimo.addChangeListener(e -> {
            if (getMinimoNexus() >= getMaximoNexus()) spinnerMaximo.setValue(getMinimoNexus() + 0.5);
        });
        spinnerMaximo.addChangeListener(e -> {
            if (getMinimoNexus() >= getMaximoNexus()) spinnerMinimo.setValue(getMaximoNexus() - 0.5);
        });
        nexus.add(fila("Velocidad mín.", spinnerMinimo, "mm/s"));
        nexus.add(fila("Velocidad máx.", spinnerMaximo, "mm/s"));

        // Controles físicos: transductor. Por defecto 25 Hz y 50 µm: ±10 mm/s con la triangular
        JPanel fisico = new JPanel();
        fisico.setLayout(new BoxLayout(fisico, BoxLayout.Y_AXIS));
        comboOnda = new JComboBox<>(Onda.values());
        comboOnda.setToolTipText("Forma de onda de la velocidad de la fuente");
        sliderFrecuencia = new JSlider(1, 100, 25);
        sliderFrecuencia.setToolTipText("Frecuencia de oscilación del transductor (Hz)");
        sliderAmplitud = new JSlider(1, 1000, 50);
        sliderAmplitud.setToolTipText("Amplitud del desplazamiento de la fuente (µm): de -A a +A");
        fisico.add(fila("Forma de onda", comboOnda, ""));
        fisico.add(filaSlider("Frecuencia", sliderFrecuencia, "Hz"));
        fisico.add(filaSlider("Amplitud", sliderAmplitud, "µm"));

        tarjetas = new JPanel(new CardLayout());
        tarjetas.add(nexus, NEXUS);
        tarjetas.add(fisico, FISICO);
        panel.add(tarjetas);

        comboCanales = new JComboBox<>(CANALES);
        comboCanales.setSelectedItem(512);
        comboCanales.setToolTipText("Canales del multicanal (con forma de onda, en un periodo completo)");
        panel.add(fila("Canales", comboCanales, ""));

        lblInfo = new JLabel();
        JPanel filaInfo = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        filaInfo.add(lblInfo);
        panel.add(filaInfo);

        comboOnda.addActionListener(e -> actualizar());
        sliderFrecuencia.addChangeListener(e -> actualizar());
        sliderAmplitud.addChangeListener(e -> actualizar());
        comboCanales.addActionListener(e -> actualizar());
        spinnerMinimo.addChangeListener(e -> actualizar());
        spinnerMaximo.addChangeListener(e -> actualizar());
        actualizar();
        return panel;
    }

    // Fila nombre / control / unidad, con el mismo ancho de etiqueta que el panel «Muestra»
    private static JPanel fila(String nombre, java.awt.Component control, String unidad) {
        JPanel fila = new JPanel(new BorderLayout(10, 0));
        fila.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
        JLabel lblNombre = new JLabel(nombre + ":");
        lblNombre.setPreferredSize(new Dimension(130, 20));
        fila.add(lblNombre, BorderLayout.WEST);
        fila.add(control, BorderLayout.CENTER);
        if (!unidad.isEmpty()) {
            JLabel lblUnidad = new JLabel(unidad);
            lblUnidad.setPreferredSize(new Dimension(40, 20));
            fila.add(lblUnidad, BorderLayout.EAST);
        }
        return fila;
    }

    private static JPanel filaSlider(String nombre, JSlider slider, String unidad) {
        JPanel fila = new JPanel(new BorderLayout(10, 0));
        fila.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
        JLabel lblNombre = new JLabel(nombre + ":");
        lblNombre.setPreferredSize(new Dimension(130, 20));
        JLabel lblValor = new JLabel(slider.getValue() + " " + unidad);
        lblValor.setPreferredSize(new Dimension(80, 20));
        slider.addChangeListener(e -> lblValor.setText(slider.getValue() + " " + unidad));
        fila.add(lblNombre, BorderLayout.WEST);
        fila.add(slider, BorderLayout.CENTER);
        fila.add(lblValor, BorderLayout.EAST);
        return fila;
    }

    public void setModoFisico(boolean fisico) {
        modoFisico = fisico;
        if (tarjetas != null) {
            ((CardLayout) tarjetas.getLayout()).show(tarjetas, fisico ? FISICO : NEXUS);
            actualizar();
        }
    }

    // Lo que resulta de los controles: velocidad máxima, paso entre canales y tiempo por canal
    private void actualizar() {
        if (lblInfo == null) return;
        int n = getCanales();
        if (!modoFisico) {
            lblInfo.setText(String.format("<html>Δv entre canales: %.4f mm/s</html>",
                    (getMaximoNexus() - getMinimoNexus()) / (n - 1)));
            return;
        }
        Onda onda = getOndaFisica();
        double vmax = getVelocidadMaximaFisica();
        double f = sliderFrecuencia.getValue();
        StringBuilder sb = new StringBuilder(String.format("<html><b>v máx = ±%.2f mm/s</b>", vmax));
        switch (onda) {
            case TRIANGULAR -> sb.append(String.format("<br>Δv por canal %.4f mm/s · %.0f µs por canal"
                    + "<br>Espectro en espejo: %d velocidades", 4 * vmax / n, 1e6 / (f * n), n / 2));
            case SINUSOIDAL -> sb.append(String.format("<br>Δv por canal de %.4f (extremos) a %.4f mm/s (centro)"
                    + "<br>%.0f µs por canal · espejo: %d velocidades",
                    vmax * (1 - Math.cos(2 * Math.PI / n)), 2 * Math.PI * vmax / n, 1e6 / (f * n), n / 2));
            case CUADRADA -> sb.append(String.format("<br>±v constante en cada semiperiodo (%.1f ms)"
                    + "<br>%d pasos de %.4f mm/s, de -v máx a +v máx", 500.0 / f, n, 2 * vmax / n));
        }
        lblInfo.setText(sb.append("</html>").toString());
    }

    private double getMinimoNexus() { return ((Number) spinnerMinimo.getValue()).doubleValue(); }
    private double getMaximoNexus() { return ((Number) spinnerMaximo.getValue()).doubleValue(); }
    private Onda getOndaFisica() { return (Onda) comboOnda.getSelectedItem(); }

    // v_max = factor · A · f, con A en mm y f en Hz (mm/s)
    private double getVelocidadMaximaFisica() {
        return getOndaFisica().factor * sliderAmplitud.getValue() / 1000.0 * sliderFrecuencia.getValue();
    }

    // --- Valores que se pasan al motor ---

    public double getVelocidadMin() { return modoFisico ? -getVelocidadMaximaFisica() : getMinimoNexus(); }
    public double getVelocidadMax() { return modoFisico ? getVelocidadMaximaFisica() : getMaximoNexus(); }
    public int getCanales() { return (Integer) comboCanales.getSelectedItem(); }

    // Valor de --onda: "lineal" con los controles de Nexus (una velocidad por canal, en orden)
    public String getOnda() { return modoFisico ? getOndaFisica().codigo : "lineal"; }

    // Para la leyenda del solapamiento y el título del gráfico
    public String descripcion() {
        if (!modoFisico) return "Lineal";
        return String.format("%s, %d Hz, %d µm", getOndaFisica().codigo, sliderFrecuencia.getValue(), sliderAmplitud.getValue());
    }
}
