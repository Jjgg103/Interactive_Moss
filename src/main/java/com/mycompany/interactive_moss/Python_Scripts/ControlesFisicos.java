package com.mycompany.interactive_moss.Python_Scripts;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSlider;
import javax.swing.JTextField;
import javax.swing.UIManager;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * Controles físicos: en lugar de pasar a Nexus el factor de Lamb-Mössbauer y el
 * campo magnético en bruto, se calculan a partir de la temperatura, de las
 * propiedades del cristal y de un campo externo aplicado.
 *
 * - Lamb-Mössbauer: modelo de Debye con la temperatura de Debye del material.
 * - Campo interno: campo hiperfino de saturación escalado por la imanación de
 *   campo medio (Brillouin), que depende del spin y de la temperatura de orden.
 * - Desplazamiento Doppler de segundo orden: se suma al isomer shift, referido a
 *   300 K (a temperatura ambiente no cambia nada).
 */
public class ControlesFisicos {
    private static final double TEMPERATURA_REFERENCIA = 300.0;
    private static final double DEBYE_POR_DEFECTO = 300.0;
    private static final String[] SPINS = {"0", "1/2", "1", "3/2", "2", "5/2", "3", "7/2"};
    private static final String[] ORDENES = {"Ferro/ferri", "Antiferro"};
    private static final String[] DIRECCIONES = {"∥ al haz", "⊥ al haz"};

    // Datos de los archivos generados por "moss_engine listar" y de la tabla magnética
    private final Map<String, double[]> datosIsotopos = new HashMap<>();  // isótopo -> {energía eV, masa u}
    private final Map<String, Double> debyeMateriales = new HashMap<>();
    private final Map<String, String[]> magnetismo = new HashMap<>();     // material -> {spin, T orden, B0, tipo}

    private String material;
    private String isotopo;
    private Runnable alCambiar = () -> {};

    private JSlider sliderTemperatura;
    private JSlider sliderCampoExterno;
    private JComboBox<String> comboDireccion;
    private JTextField txtDebye;
    private JComboBox<String> comboSpin;
    private JComboBox<String> comboOrden;
    private JTextField txtTemperaturaOrden;
    private JTextField txtCampoSaturacion;
    private JLabel lblResultado;

    // Últimos valores válidos de los campos de texto
    private double debye = DEBYE_POR_DEFECTO;
    private double temperaturaOrden = 0;
    private double campoSaturacion = 0;

    public ControlesFisicos() {
        cargarDatos();
    }

    public JPanel crearPanel() {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createTitledBorder("Muestra y entorno"));

        // Temperatura de 1 a 1500 K
        sliderTemperatura = new JSlider(1, 1500, 300);
        panel.add(fila("Temperatura", sliderTemperatura, "K", 1));

        // Campo externo de 0 a 15 T en pasos de 0.1 T
        sliderCampoExterno = new JSlider(0, 150, 0);
        panel.add(fila("Campo externo", sliderCampoExterno, "T", 10));

        // Propiedades del cristal (se rellenan al elegir el material y se pueden editar)
        // y dirección del campo externo, en una cuadrícula de 3 filas x 4 columnas
        JPanel cristal = new JPanel(new GridLayout(3, 4, 5, 3));
        cristal.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
        txtDebye = new JTextField(6);
        txtTemperaturaOrden = new JTextField(6);
        txtCampoSaturacion = new JTextField(6);
        comboSpin = new JComboBox<>(SPINS);
        comboOrden = new JComboBox<>(ORDENES);
        comboDireccion = new JComboBox<>(DIRECCIONES);
        comboDireccion.setToolTipText("Dirección del campo externo respecto al haz");
        txtDebye.setToolTipText("Temperatura de Debye del cristal (K)");
        txtTemperaturaOrden.setToolTipText("Temperatura de Curie o de Néel (K)");
        txtCampoSaturacion.setToolTipText("Campo hiperfino del material a 0 K (T)");
        comboSpin.setToolTipText("Spin del ion magnético (0 = sin orden magnético)");
        cristal.add(new JLabel("θ Debye (K):"));  cristal.add(txtDebye);
        cristal.add(new JLabel("Spin S:"));       cristal.add(comboSpin);
        cristal.add(new JLabel("T orden (K):"));  cristal.add(txtTemperaturaOrden);
        cristal.add(new JLabel("B hf 0 K (T):")); cristal.add(txtCampoSaturacion);
        cristal.add(new JLabel("Orden:"));        cristal.add(comboOrden);
        cristal.add(new JLabel("Campo ext.:"));   cristal.add(comboDireccion);
        panel.add(cristal);

        lblResultado = new JLabel();
        JPanel filaResultado = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        filaResultado.add(lblResultado);
        panel.add(filaResultado);

        sliderTemperatura.addChangeListener(e -> actualizar());
        sliderCampoExterno.addChangeListener(e -> actualizar());
        comboDireccion.addActionListener(e -> actualizar());
        comboSpin.addActionListener(e -> actualizar());
        comboOrden.addActionListener(e -> actualizar());
        alEditar(txtDebye);
        alEditar(txtTemperaturaOrden);
        alEditar(txtCampoSaturacion);

        cargarMaterial();
        return panel;
    }

    // Fila nombre / slider / valor, como en HyperfineParameter
    private JPanel fila(String nombre, JSlider slider, String unidad, int divisor) {
        JPanel fila = new JPanel(new BorderLayout(10, 0));
        fila.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
        JLabel lblNombre = new JLabel(nombre + ":");
        lblNombre.setPreferredSize(new Dimension(130, 20));
        String formato = divisor == 1 ? "%.0f %s" : "%.1f %s";
        JLabel lblValor = new JLabel(String.format(formato, slider.getValue() / (double) divisor, unidad));
        lblValor.setPreferredSize(new Dimension(80, 20));
        slider.addChangeListener(e -> lblValor.setText(String.format(formato, slider.getValue() / (double) divisor, unidad)));

        fila.add(lblNombre, BorderLayout.WEST);
        fila.add(slider, BorderLayout.CENTER);
        fila.add(lblValor, BorderLayout.EAST);
        return fila;
    }

    private void alEditar(JTextField campo) {
        campo.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { actualizar(); }
            @Override public void removeUpdate(DocumentEvent e) { actualizar(); }
            @Override public void changedUpdate(DocumentEvent e) { actualizar(); }
        });
    }

    // Se llama cuando cambia cualquier control (por ejemplo, para activar o no "Isotrópico")
    public void setAlCambiar(Runnable r) {
        alCambiar = r;
    }

    public void setMaterial(String material) {
        this.material = material;
        cargarMaterial();
    }

    public void setIsotopo(String isotopo) {
        this.isotopo = isotopo;
        actualizar();
    }

    // Rellena las propiedades del cristal con los valores de la tabla para el material actual
    private void cargarMaterial() {
        if (txtDebye == null) return;  // el panel aún no existe
        Double d = material == null ? null : debyeMateriales.get(material);
        txtDebye.setText(formatear(d != null ? d : DEBYE_POR_DEFECTO));
        String[] m = material == null ? null : magnetismo.get(material);
        if (m != null) {
            comboSpin.setSelectedItem(m[0]);
            txtTemperaturaOrden.setText(m[1]);
            txtCampoSaturacion.setText(m[2]);
            comboOrden.setSelectedIndex(m[3].equalsIgnoreCase("AF") ? 1 : 0);
        } else {
            comboSpin.setSelectedItem("0");
            txtTemperaturaOrden.setText("0");
            txtCampoSaturacion.setText("0");
            comboOrden.setSelectedIndex(0);
        }
        actualizar();
    }

    private void actualizar() {
        if (lblResultado == null) return;
        debye = leer(txtDebye, debye, true);
        temperaturaOrden = leer(txtTemperaturaOrden, temperaturaOrden, false);
        campoSaturacion = leer(txtCampoSaturacion, campoSaturacion, false);

        // Dos líneas cortas para que el panel no se ensanche
        StringBuilder sb = new StringBuilder("<html>");
        double f = getLambMoessbauer();
        sb.append(Double.isNaN(f) ? "<b>f</b> sin datos del isótopo" : String.format("<b>f = %.3f</b>", f));
        double sod = getCorreccionIsomerShift();
        if (!Double.isNaN(sod)) {
            sb.append(String.format(" · IS Doppler 2º orden: %+.3f mm/s", sod));
        }
        sb.append(String.format("<br>B interno %.1f T · <b>B efectivo %.1f T</b>", getCampoInterno(), getCampoEfectivo()));
        if (isOrientado()) {
            sb.append(" · orientado");
        }
        sb.append("</html>");
        lblResultado.setText(sb.toString());
        alCambiar.run();
    }

    // Lee un número del campo; si no es válido lo marca en rojo y devuelve el valor anterior
    private static double leer(JTextField campo, double anterior, boolean positivo) {
        try {
            double v = Double.parseDouble(campo.getText().trim().replace(',', '.'));
            if (Double.isFinite(v) && (positivo ? v > 0 : v >= 0)) {
                campo.setBackground(UIManager.getColor("TextField.background"));
                return v;
            }
        } catch (NumberFormatException e) {
            // se marca abajo
        }
        campo.setBackground(new Color(255, 200, 200));
        return anterior;
    }

    // --- Valores que se pasan a Nexus ---

    public double getTemperatura() { return sliderTemperatura.getValue(); }

    // Sliders que también se pueden fijar desde el diálogo "Set HF (Manual)"
    JSlider sliderTemperatura() { return sliderTemperatura; }
    JSlider sliderCampoExterno() { return sliderCampoExterno; }
    public double getCampoExterno() { return sliderCampoExterno.getValue() / 10.0; }

    // NaN si no hay datos del isótopo (DatosIsotopos.txt)
    public double getLambMoessbauer() {
        double[] iso = isotopo == null ? null : datosIsotopos.get(isotopo);
        if (iso == null) return Double.NaN;
        return FisicaMossbauer.lambMoessbauer(getTemperatura(), debye, iso[0], iso[1]);
    }

    // Desplazamiento Doppler de segundo orden respecto a 300 K (mm/s); NaN sin datos del isótopo
    public double getCorreccionIsomerShift() {
        double[] iso = isotopo == null ? null : datosIsotopos.get(isotopo);
        if (iso == null) return Double.NaN;
        return FisicaMossbauer.dopplerSegundoOrden(getTemperatura(), debye, iso[1])
             - FisicaMossbauer.dopplerSegundoOrden(TEMPERATURA_REFERENCIA, debye, iso[1]);
    }

    private double getSpin() {
        String s = (String) comboSpin.getSelectedItem();
        String[] partes = s.split("/");
        return partes.length == 2 ? Double.parseDouble(partes[0]) / Double.parseDouble(partes[1]) : Double.parseDouble(s);
    }

    private boolean isAntiferro() {
        return comboOrden.getSelectedIndex() == 1;
    }

    // Campo hiperfino de la muestra: saturación × imanación reducida de campo medio
    public double getCampoInterno() {
        return campoSaturacion * FisicaMossbauer.imanacionReducida(getTemperatura(), temperaturaOrden, getSpin());
    }

    /**
     * Campo que ve el núcleo.
     * - Ferro/ferrimagnético: el campo externo alinea la imanación y el hiperfino es
     *   antiparalelo a ella (contribución de polarización del core), así que se restan.
     * - Antiferromagnético: las subredes quedan perpendiculares al campo (spin-flop),
     *   así que se suman en cuadratura.
     * - Sin orden: solo el campo externo.
     */
    public double getCampoEfectivo() {
        double interno = getCampoInterno();
        double externo = getCampoExterno();
        if (interno == 0) return externo;
        return isAntiferro() ? Math.hypot(interno, externo) : Math.abs(interno - externo);
    }

    /**
     * true si el campo externo fija la dirección del campo en el núcleo: entonces el sitio
     * no es isotrópico y el campo va en la dirección elegida. En un antiferromagnético la
     * orientación no queda definida de forma sencilla, y se respeta la casilla "Isotrópico".
     */
    public boolean isOrientado() {
        return getCampoExterno() > 0 && !(isAntiferro() && getCampoInterno() > 0);
    }

    // Ángulo del campo respecto al haz (grados), con sentido solo si isOrientado()
    public double getCampoTheta() {
        return comboDireccion.getSelectedIndex() == 0 ? 0.0 : 90.0;
    }

    // --- Carga de archivos ---

    private void cargarDatos() {
        for (String[] p : leerPares("DatosIsotopos.txt")) {
            String[] v = p[1].split(";");
            if (v.length == 2) {
                try {
                    datosIsotopos.put(p[0], new double[] {Double.parseDouble(v[0]), Double.parseDouble(v[1])});
                } catch (NumberFormatException e) {
                    System.out.println("Línea ignorada en DatosIsotopos.txt: " + p[0]);
                }
            }
        }
        for (String[] p : leerPares("DebyeMateriales.txt")) {
            try {
                debyeMateriales.put(p[0], Double.parseDouble(p[1]));
            } catch (NumberFormatException e) {
                System.out.println("Línea ignorada en DebyeMateriales.txt: " + p[0]);
            }
        }
        for (String[] p : leerPares("MagnetismoMateriales.txt")) {
            String[] v = p[1].split(";");
            if (v.length == 4) {
                magnetismo.put(p[0], new String[] {v[0].trim(), v[1].trim(), v[2].trim(), v[3].trim()});
            }
        }
    }

    // Líneas "clave=valor" de un archivo de la carpeta de scripts; ignora vacías y comentarios (#)
    private static List<String[]> leerPares(String nombre) {
        List<String[]> pares = new ArrayList<>();
        TxT_Reader lector = new TxT_Reader();
        lector.setRuta(Configuracion.archivo(nombre).toString());
        for (String linea : lector.ArxiV()) {
            linea = linea.trim();
            if (linea.isEmpty() || linea.startsWith("#")) continue;
            String[] partes = linea.split("=", 2);
            if (partes.length == 2) {
                pares.add(new String[] {partes[0].trim(), partes[1].trim()});
            }
        }
        return pares;
    }

    private static String formatear(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }
}
