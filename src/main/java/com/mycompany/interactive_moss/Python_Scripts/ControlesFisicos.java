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
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSlider;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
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
 * - Áreas de los picos, como en Recoil: en lugar de la casilla "Isotrópico" y de
 *   los ángulos de Euler del cuadrupolo se eligen la razón A2/A3 del sextete y la
 *   A+/A- del doblete, que se traducen en los ángulos del campo y del gradiente
 *   de campo eléctrico respecto al haz. Sin campo externo que la oriente, esas
 *   razones son las de la muestra a incidencia normal: al inclinarla (panel
 *   «Muestra») los ángulos giran con ella.
 */
public class ControlesFisicos {
    private static final double TEMPERATURA_REFERENCIA = 300.0;
    private static final double DEBYE_POR_DEFECTO = 300.0;
    private static final String[] SPINS = {"0", "1/2", "1", "3/2", "2", "5/2", "3", "7/2"};
    private static final String[] ORDENES = {"Ferro/ferri", "Antiferro"};

    // Datos de los archivos generados por "moss_engine listar" y de la tabla magnética
    private final Map<String, double[]> datosIsotopos = new HashMap<>();  // isótopo -> {energía eV, masa u[, spin fundamental, spin excitado]}
    private final Map<String, Double> debyeMateriales = new HashMap<>();
    private final Map<String, String[]> magnetismo = new HashMap<>();     // material -> {spin, T orden, B0, tipo}

    private String material;
    private String isotopo;
    private double anguloMuestra = 0;   // normal de la muestra con el haz (grados), del panel «Muestra»
    private Runnable alCambiar = () -> {};

    private JSlider sliderTemperatura;
    private JSlider sliderCampoExterno;
    private JSlider sliderAnguloCampo;
    private JTextField txtDebye;
    private JComboBox<String> comboSpin;
    private JComboBox<String> comboOrden;
    private JTextField txtTemperaturaOrden;
    private JTextField txtCampoSaturacion;
    private JLabel lblResultado;

    // Áreas de los picos (se muestran con el botón de crearBotonAreas)
    private JPanel panelAreas;
    private JCheckBox checkPolvo;
    private JSlider sliderSextete;
    private JSlider sliderDoblete;
    private JLabel lblAreas;
    private boolean polvoElegido = true;   // lo que marcó el usuario; el campo externo puede anularlo
    private boolean sincronizando = false; // evita el bucle A2/A3 <-> ángulo del campo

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

        // Ángulo del campo externo respecto al haz, de 0° a 180° en pasos de 0.1°. Con haz no polarizado,
        // θ y 180° - θ dan el mismo espectro, pero no el mismo ángulo con una muestra inclinada.
        sliderAnguloCampo = new JSlider(0, 1800, 0);
        sliderAnguloCampo.setToolTipText("Ángulo entre el campo externo y el haz (0° = paralelo, 90° = perpendicular)");
        panel.add(fila("Ángulo del campo", sliderAnguloCampo, "°", 10));

        // Propiedades del cristal (se rellenan al elegir el material y se pueden editar)
        JPanel cristal = new JPanel(new GridLayout(3, 4, 5, 3));
        cristal.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
        txtDebye = new JTextField(6);
        txtTemperaturaOrden = new JTextField(6);
        txtCampoSaturacion = new JTextField(6);
        comboSpin = new JComboBox<>(SPINS);
        comboOrden = new JComboBox<>(ORDENES);
        txtDebye.setToolTipText("Temperatura de Debye del cristal (K)");
        txtTemperaturaOrden.setToolTipText("Temperatura de Curie o de Néel (K)");
        txtCampoSaturacion.setToolTipText("Campo hiperfino del material a 0 K (T)");
        comboSpin.setToolTipText("Spin del ion magnético (0 = sin orden magnético)");
        cristal.add(new JLabel("θ Debye (K):"));  cristal.add(txtDebye);
        cristal.add(new JLabel("Spin S:"));       cristal.add(comboSpin);
        cristal.add(new JLabel("T orden (K):"));  cristal.add(txtTemperaturaOrden);
        cristal.add(new JLabel("B hf 0 K (T):")); cristal.add(txtCampoSaturacion);
        cristal.add(new JLabel("Orden:"));        cristal.add(comboOrden);
        panel.add(cristal);

        lblResultado = new JLabel();
        JPanel filaResultado = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        filaResultado.add(lblResultado);
        panel.add(filaResultado);

        panelAreas = crearPanelAreas();
        panelAreas.setVisible(false);
        panel.add(panelAreas);

        sliderTemperatura.addChangeListener(e -> actualizar());
        sliderCampoExterno.addChangeListener(e -> actualizar());
        sliderAnguloCampo.addChangeListener(e -> actualizar());
        comboSpin.addActionListener(e -> actualizar());
        comboOrden.addActionListener(e -> actualizar());
        alEditar(txtDebye);
        alEditar(txtTemperaturaOrden);
        alEditar(txtCampoSaturacion);

        cargarMaterial();
        return panel;
    }

    /**
     * Áreas relativas de los picos, como en Recoil. Sustituyen a la casilla "Isotrópico"
     * y a los ángulos de Euler del cuadrupolo de los controles de Nexus:
     * - Polvo: orientaciones al azar (sextete 3:2:1, doblete simétrico).
     * - A2/A3 del sextete (0 a 4): fija el ángulo del campo hiperfino con la normal de la muestra
     *   (con el haz si la muestra no está inclinada). Si el campo externo orienta la muestra, va
     *   ligado al ángulo del campo externo con el haz.
     * - A+/A- del doblete (0.6 a 3): fija el ángulo del gradiente de campo eléctrico con la normal.
     */
    private JPanel crearPanelAreas() {
        JPanel areas = new JPanel();
        areas.setLayout(new BoxLayout(areas, BoxLayout.Y_AXIS));
        areas.setBorder(BorderFactory.createTitledBorder("Áreas de los picos"));

        checkPolvo = new JCheckBox("Polvo (orientaciones al azar: 3:2:1)", true);
        JPanel filaPolvo = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        filaPolvo.add(checkPolvo);
        areas.add(filaPolvo);

        // A2/A3 de 0.00 a 4.00 y A+/A- de 0.60 a 3.00, en pasos de 0.01
        sliderSextete = new JSlider(0, 400, 200);
        sliderSextete.setToolTipText("Razón entre las áreas de las líneas 2 y 3 del sextete (3 : x : 1)");
        areas.add(fila("A2/A3 (sextete)", sliderSextete, "", 100));
        sliderDoblete = new JSlider(60, 300, 100);
        sliderDoblete.setToolTipText("Razón entre las áreas de la línea de mayor y de menor velocidad del doblete");
        areas.add(fila("A+/A− (doblete)", sliderDoblete, "", 100));

        lblAreas = new JLabel();
        lblAreas.setToolTipText("Razones en el límite de muestra delgada; en una muestra gruesa la saturación las acerca a 1");
        JPanel filaInfo = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        filaInfo.add(lblAreas);
        areas.add(filaInfo);

        checkPolvo.addActionListener(e -> {
            polvoElegido = checkPolvo.isSelected();
            actualizar();
        });
        sliderSextete.addChangeListener(e -> {
            // Con la muestra orientada, A2/A3 y el ángulo del campo externo son lo mismo
            // (en el mismo lado de 90° en que estaba el campo)
            if (!sincronizando && isOrientado()) {
                sincronizando = true;
                double angulo = FisicaMossbauer.anguloSextete(getRazonSextete());
                if (getAnguloCampoExterno() > 90) angulo = 180 - angulo;
                sliderAnguloCampo.setValue((int) Math.round(angulo * 10));
                sincronizando = false;
            }
            actualizar();
        });
        sliderDoblete.addChangeListener(e -> actualizar());
        return areas;
    }

    // Botón que muestra u oculta las áreas de los picos (va junto a los demás botones del panel)
    public JToggleButton crearBotonAreas() {
        JToggleButton boton = new JToggleButton("Áreas de picos");
        boton.setToolTipText("Muestra las razones de áreas de los picos (A2/A3, A+/A−), como en Recoil");
        boton.addActionListener(e -> {
            panelAreas.setVisible(boton.isSelected());
            panelAreas.revalidate();
        });
        return boton;
    }

    // Fila nombre / slider / valor, como en HyperfineParameter
    private JPanel fila(String nombre, JSlider slider, String unidad, int divisor) {
        JPanel fila = new JPanel(new BorderLayout(10, 0));
        fila.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
        JLabel lblNombre = new JLabel(nombre + ":");
        lblNombre.setPreferredSize(new Dimension(130, 20));
        String formato = divisor == 1 ? "%.0f %s" : divisor == 10 ? "%.1f %s" : "%.2f %s";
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

    public void setMaterial(String material) {
        this.material = material;
        cargarMaterial();
    }

    public void setIsotopo(String isotopo) {
        this.isotopo = isotopo;
        actualizar();
    }

    // Inclinación de la muestra (grados), del panel «Muestra»
    public void setAnguloMuestra(double angulo) {
        this.anguloMuestra = angulo;
        actualizar();
    }

    // Se llama cuando cambia cualquier control (por ejemplo, para el ángulo campo–muestra)
    public void setAlCambiar(Runnable r) {
        alCambiar = r;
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
        actualizarAreas();
        alCambiar.run();
    }

    private void actualizarAreas() {
        if (lblAreas == null) return;
        boolean orientado = isOrientado();
        // Si el campo externo orienta la muestra, deja de ser un polvo (sin perder lo que eligió el usuario)
        checkPolvo.setEnabled(!orientado);
        checkPolvo.setSelected(orientado ? false : polvoElegido);
        checkPolvo.setToolTipText(orientado ? "El campo externo orienta la muestra" : null);
        boolean polvo = isIsotropico();
        sliderSextete.setEnabled(!polvo);
        sliderDoblete.setEnabled(!polvo);
        if (orientado && !sincronizando) {
            sincronizando = true;
            sliderSextete.setValue((int) Math.round(FisicaMossbauer.razonSextete(getCampoTheta()) * 100));
            sincronizando = false;
        }

        StringBuilder sb = new StringBuilder("<html>");
        if (polvo) {
            sb.append("Polvo: sextete 3 : 2 : 1, doblete 1 : 1");
        } else if (orientado) {
            sb.append(String.format("Sextete 3 : %.2f : 1 → θ campo %.1f° · β EFG %.1f°",
                    getRazonSextete(), getCampoTheta(), getQuadrupoleBeta()));
            sb.append("<br>A2/A3 ligado al ángulo del campo externo");
        } else {
            sb.append(String.format("Con la normal: θ campo %.1f° · β EFG %.1f°",
                    FisicaMossbauer.anguloSextete(getRazonSextete()), FisicaMossbauer.anguloDoblete(getRazonDoblete())));
            if (anguloMuestra > 0) {
                // Lo que se ve con la muestra inclinada: los ángulos con el haz giran con ella
                sb.append(String.format("<br>Muestra a %.1f°: A2/A3 = %.2f (θ %.1f° · β %.1f° con el haz)",
                        anguloMuestra, FisicaMossbauer.razonSextete(getCampoTheta()), getCampoTheta(), getQuadrupoleBeta()));
            }
        }
        if (!isTransicionDipolar()) {
            sb.append("<br><i>").append(isotopo).append(" no es 1/2 → 3/2: las razones son orientativas</i>");
        }
        sb.append("</html>");
        lblAreas.setText(sb.toString());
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
    JSlider sliderAnguloCampo() { return sliderAnguloCampo; }
    public double getCampoExterno() { return sliderCampoExterno.getValue() / 10.0; }
    public double getAnguloCampoExterno() { return sliderAnguloCampo.getValue() / 10.0; }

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
     * orientación no queda definida de forma sencilla, y se respeta la opción "Polvo".
     */
    public boolean isOrientado() {
        return getCampoExterno() > 0 && !(isAntiferro() && getCampoInterno() > 0);
    }

    // Sitio isotrópico de Nexus: polvo elegido y sin campo externo que oriente la muestra
    public boolean isIsotropico() {
        return polvoElegido && !isOrientado();
    }

    private double getRazonSextete() { return sliderSextete.getValue() / 100.0; }
    private double getRazonDoblete() { return sliderDoblete.getValue() / 100.0; }

    /**
     * Ángulo del campo hiperfino respecto al haz (grados): el del campo externo si orienta
     * la muestra; si no, el que da la razón A2/A3 con la normal, girado con la muestra
     * (campo, normal y haz en el mismo plano). En un polvo no importa y es 0°
     * (campo paralelo al eje principal del gradiente, como en los controles de Nexus por defecto).
     */
    public double getCampoTheta() {
        if (isOrientado()) return getAnguloCampoExterno();
        return isIsotropico() ? 0.0 : FisicaMossbauer.anguloSextete(getRazonSextete()) + anguloMuestra;
    }

    // Ángulo β del gradiente de campo eléctrico con el haz (α = γ = 0): el que da la razón A+/A-
    // con la normal, girado con la muestra (el gradiente es del cristal, no lo mueve el campo)
    public double getQuadrupoleBeta() {
        return isIsotropico() ? 0.0 : FisicaMossbauer.anguloDoblete(getRazonDoblete()) + anguloMuestra;
    }

    // Controles en bruto para la ventana interactiva (moss_engine interactivo --modo=fisico),
    // que repite los cálculos de esta clase: los campos de texto inválidos pasan su último valor válido
    public List<String> argumentosInteractivo() {
        List<String> argumentos = new ArrayList<>(List.of(
                "--temperatura=" + getTemperatura(),
                "--campo-externo=" + getCampoExterno(),
                "--angulo-campo=" + getAnguloCampoExterno(),
                "--debye=" + debye,
                "--spin=" + comboSpin.getSelectedItem(),
                "--temperatura-orden=" + temperaturaOrden,
                "--campo-saturacion=" + campoSaturacion,
                "--razon-sextete=" + getRazonSextete(),
                "--razon-doblete=" + getRazonDoblete(),
                polvoElegido ? "--polvo" : "--no-polvo"));
        if (isAntiferro()) {
            argumentos.add("--antiferro");
        }
        return argumentos;
    }

    // true si la transición es 1/2 -> 3/2 (como ⁵⁷Fe) o si no se conocen los spins
    private boolean isTransicionDipolar() {
        double[] iso = isotopo == null ? null : datosIsotopos.get(isotopo);
        if (iso == null || iso.length < 4) return true;
        return iso[2] == 0.5 && iso[3] == 1.5;
    }

    // --- Carga de archivos ---

    private void cargarDatos() {
        // "isótopo=energía;masa" o, desde que "listar" escribe los spins, "isótopo=energía;masa;spin_g;spin_e"
        for (String[] p : leerPares("DatosIsotopos.txt")) {
            String[] v = p[1].split(";");
            if (v.length == 2 || v.length == 4) {
                try {
                    double[] datos = new double[v.length];
                    for (int i = 0; i < v.length; i++) {
                        datos[i] = Double.parseDouble(v[i]);
                    }
                    datosIsotopos.put(p[0], datos);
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
