package com.mycompany.interactive_moss;

import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JTextField;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * Datos experimentales de un espectro cargado, para la verificación. Cada dato que el usuario
 * no conozca se marca como «libre» y el motor lo ajusta. La escala de velocidad también puede
 * ser aproximada o desconocida: el motor la ajusta en cada hipótesis, pero entonces solo se
 * pueden confirmar materiales si el espectro tiene datos de sobra (varios componentes), y la
 * fórmula química de la muestra ayuda a descartar candidatos.
 */
public class PanelDatosExperimentales extends JPanel {
    /** Referencia del IS: lo que hay que sumar al IS medido para tenerlo respecto al α-Fe (mm/s). */
    private record Referencia(String nombre, double valor) {
        @Override public String toString() { return nombre; }
    }
    // Desplazamiento isomérico del α-Fe respecto a fuentes de ⁵⁷Co habituales (valores de
    // bibliografía, a temperatura ambiente)
    private static final Referencia[] REFERENCIAS = {
        new Referencia("α-Fe", 0.0),
        new Referencia("Fuente ⁵⁷Co en Rh (+0.114)", 0.114),
        new Referencia("Fuente ⁵⁷Co en Pd (+0.185)", 0.185),
        new Referencia("Fuente ⁵⁷Co en Cu (+0.226)", 0.226),
        new Referencia("Otra (valor)", Double.NaN),
    };

    /** Precisión de la escala de velocidad: intervalo de k (velocidad real = k · nominal). */
    private record Precision(String nombre, double margen) {
        @Override public String toString() { return nombre; }
    }
    private static final Precision[] PRECISIONES = {
        new Precision("exacta", 0.0),
        new Precision("aproximada (± 5 %)", 0.05),
        new Precision("aproximada (± 10 %)", 0.10),
        new Precision("aproximada (± 25 %)", 0.25),
        new Precision("desconocida", Double.NaN),
    };
    // Con la velocidad máxima desconocida se toma 10 mm/s como nominal: la real, entre 1 y 16 mm/s
    private static final double VMAX_NOMINAL = 10.0;
    private static final double[] ESCALA_DESCONOCIDA_VMAX = {0.1, 1.6};
    private static final double[] ESCALA_DESCONOCIDA_ARCHIVO = {0.2, 5.0};
    private static final Set<String> ELEMENTOS = Set.of(("H He Li Be B C N O F Ne Na Mg Al Si P S Cl Ar K Ca Sc Ti V Cr "
            + "Mn Fe Co Ni Cu Zn Ga Ge As Se Br Kr Rb Sr Y Zr Nb Mo Tc Ru Rh Pd Ag Cd In Sn Sb Te I Xe Cs Ba La Ce Pr "
            + "Nd Pm Sm Eu Gd Tb Dy Ho Er Tm Yb Lu Hf Ta W Re Os Ir Pt Au Hg Tl Pb Bi Po At Rn Fr Ra Ac Th Pa U Np Pu")
            .split(" "));

    // Referencias habituales de otros isótopos: el IS se da respecto a su patrón
    private static final Referencia[] REFERENCIAS_OTRAS = {
        new Referencia("Patrón del isótopo (CaSnO3 en ¹¹⁹Sn)", 0.0),
        new Referencia("Otra (valor)", Double.NaN),
    };

    private final File carpeta;
    private final boolean porCanal;
    private final JComboBox<String> comboIsotopo = new JComboBox<>(
            com.mycompany.interactive_moss.Python_Scripts.VerificarEspectro.isotoposAnalizables().toArray(new String[0]));
    private final List<Runnable> alCambiarIsotopo = new ArrayList<>();

    private final JRadioButton calAlfaFe = new JRadioButton("Espectro de α-Fe", true);
    private final JRadioButton calRecoil = new JRadioButton("Calibración de Recoil (.cal)");
    private final JRadioButton calVmax = new JRadioButton("Sin calibración: velocidad máxima");
    private final JComboBox<Precision> comboEscala = new JComboBox<>(PRECISIONES);
    private final JLabel lblAlfaFe = new JLabel("(sin elegir)");
    private final JLabel lblRecoil = new JLabel("(sin elegir)");
    private final JButton botonAlfaFe = new JButton("...");
    private final JButton botonRecoil = new JButton("...");
    private final JTextField txtVmax = campo("10.0");
    private final JTextField txtPlegado = campo("255.5");
    private final JCheckBox librePlegado = new JCheckBox("libre", true);
    private File archivoAlfaFe, archivoRecoil;

    private final JComboBox<Referencia> comboReferencia = new JComboBox<>(REFERENCIAS);
    private final JTextField txtReferencia = campo("0.0");
    private final JCheckBox libreReferencia = new JCheckBox("libre");
    private final JLabel lblReferenciaCal = new JLabel("α-Fe (lo fija la calibración)");
    private final JLabel lblReferenciaNota = new JLabel();

    private final JTextField txtAnchura = campo("0.20");
    private final JCheckBox libreAnchura = new JCheckBox("libre", true);
    private final JLabel lblAnchuraCal = new JLabel(" ");
    private final JTextField txtPendiente = campo("0.0");
    private final JCheckBox librePendiente = new JCheckBox("libre", true);
    private final JTextField txtFormula = new JTextField(14);
    private final JTextField txtTemperatura = campo("295");
    private final JCheckBox libreTemperatura = new JCheckBox("libre");

    public PanelDatosExperimentales(File espectro, boolean porCanal) {
        super(new GridBagLayout());
        this.carpeta = espectro.getParentFile();
        this.porCanal = porCanal;
        setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        GridBagConstraints g = new GridBagConstraints();
        g.gridx = 0;
        g.gridy = 0;
        g.anchor = GridBagConstraints.WEST;
        g.fill = GridBagConstraints.HORIZONTAL;
        g.weightx = 1;
        g.insets = new Insets(2, 0, 2, 0);

        titulo(g, "Datos experimentales");
        nota(g, "Lo que no se conozca, márquelo como «libre»: se ajusta con los datos.");

        // ---- Isótopo
        titulo(g, "Isótopo resonante");
        fila(g, sangria(comboIsotopo));
        nota(g, "Isótopos con transición 1/2 → 3/2 (⁵⁷Fe, ¹¹⁹Sn...). Solo se comparan las huellas del isótopo.");
        comboIsotopo.addActionListener(e -> cambiarIsotopo());

        // ---- Calibración de velocidad
        titulo(g, "Calibración de velocidad");
        if (porCanal) {
            nota(g, "El espectro está por canal. La escala de velocidad no puede ser libre: "
                    + "B, QS e IS escalan con ella.");
            ButtonGroup grupo = new ButtonGroup();
            grupo.add(calAlfaFe);
            grupo.add(calRecoil);
            grupo.add(calVmax);
            calAlfaFe.setToolTipText("Espectro de una lámina de α-Fe por canal, medido con el mismo transductor "
                    + "(recomendado: corrige la no linealidad)");
            calRecoil.setToolTipText("Archivo .cal de Recoil (solo su parte lineal)");
            calVmax.setToolTipText("Velocidad máxima de la onda triangular, si no hay calibración");
            fila(g, calAlfaFe);
            fila(g, sangria(lblAlfaFe, botonAlfaFe));
            fila(g, calRecoil);
            fila(g, sangria(lblRecoil, botonRecoil));
            fila(g, calVmax);
            fila(g, sangria(txtVmax, new JLabel("mm/s")));
            fila(g, sangria(comboEscala));
            fila(g, sangria(new JLabel("Plegado (canal del pico)")));
            fila(g, sangria(txtPlegado, librePlegado));
            botonAlfaFe.addActionListener(e -> elegirAlfaFe());
            botonRecoil.addActionListener(e -> elegirRecoil());
            // Propone el .cal si en la carpeta del espectro hay uno solo
            File[] cals = carpeta == null ? null : carpeta.listFiles((d, n) -> n.toLowerCase().endsWith(".cal"));
            if (cals != null && cals.length == 1) {
                archivoRecoil = cals[0];
                lblRecoil.setText(cals[0].getName());
            }
            for (JRadioButton b : new JRadioButton[] {calAlfaFe, calRecoil, calVmax}) b.addActionListener(e -> actualizar());
            libreLigado(librePlegado, txtPlegado);
        } else {
            nota(g, "El archivo ya trae la velocidad. ¿Es fiable su escala?");
            fila(g, sangria(comboEscala));
        }
        comboEscala.setToolTipText("Si no es exacta, la escala se ajusta con la biblioteca en cada hipótesis");
        comboEscala.addActionListener(e -> actualizar());

        // ---- Referencia del IS
        titulo(g, "Referencia del IS");
        fila(g, lblReferenciaCal);
        fila(g, lblReferenciaNota);
        fila(g, comboReferencia);
        fila(g, sangria(txtReferencia, new JLabel("mm/s"), libreReferencia));
        libreReferencia.setToolTipText("Busca el desplazamiento común de todos los IS que mejor encaja con la biblioteca");
        comboReferencia.addActionListener(e -> {
            Referencia r = (Referencia) comboReferencia.getSelectedItem();
            if (r != null && !Double.isNaN(r.valor())) txtReferencia.setText(String.format(Locale.ROOT, "%.3f", r.valor()));
            actualizar();
        });
        libreReferencia.addActionListener(e -> actualizar());

        // ---- Líneas y línea base
        titulo(g, "Líneas");
        fila(g, new JLabel("Anchura mínima de las líneas"));
        fila(g, sangria(txtAnchura, new JLabel("mm/s"), libreAnchura));
        fila(g, sangria(lblAnchuraCal));
        fila(g, new JLabel("Pendiente de la línea base"));
        fila(g, sangria(txtPendiente, new JLabel("por mm/s"), librePendiente));
        txtAnchura.setToolTipText("Ninguna línea será más estrecha (la del equipo: fuente y detector)");
        txtPendiente.setToolTipText("0 si el espectro está bien plegado y normalizado");
        libreLigado(libreAnchura, txtAnchura);
        libreLigado(librePendiente, txtPendiente);

        // ---- Muestra
        titulo(g, "Muestra");
        fila(g, new JLabel("Temperatura de la medida"));
        fila(g, sangria(txtTemperatura, new JLabel("K"), libreTemperatura));
        txtTemperatura.setToolTipText("Las huellas se pasan a esta temperatura (IS por el Doppler de segundo orden, "
                + "campo por la imanación)");
        libreTemperatura.setToolTipText("Busca la temperatura que mejor explica el espectro con cada candidato");
        libreLigado(libreTemperatura, txtTemperatura);
        fila(g, new JLabel("Fórmula química o elementos"));
        fila(g, sangria(txtFormula));
        nota(g, "Opcional, p. ej. «Fe2O3» o «Fe, O, C». Descarta los materiales con elementos que la "
                + "muestra no tiene. Muy útil sin calibración.");

        // Relleno para que todo quede arriba
        g.weighty = 1;
        add(new JLabel(), g);
        actualizar();
    }

    /**
     * Argumentos del motor para "verificar". Si falta un archivo de calibración lo pide; lanza
     * IllegalArgumentException con un mensaje para el usuario si falta un dato o no es un número.
     */
    public List<String> argumentos() {
        List<String> a = new ArrayList<>();
        boolean referenciaPorCalibracion = false;
        a.addAll(List.of("--isotopo", getIsotopo()));
        if (porCanal) {
            if (calAlfaFe.isSelected()) {
                if (archivoAlfaFe == null && !elegirAlfaFe()) throw new IllegalArgumentException("Elija el espectro de α-Fe.");
                a.addAll(List.of("--calibracion-alfa-fe", archivoAlfaFe.getAbsolutePath()));
                referenciaPorCalibracion = esHierro();
            } else if (calRecoil.isSelected()) {
                if (archivoRecoil == null && !elegirRecoil()) throw new IllegalArgumentException("Elija el archivo .cal.");
                a.addAll(List.of("--calibracion", archivoRecoil.getAbsolutePath()));
                referenciaPorCalibracion = esHierro();
            } else {
                Precision p = (Precision) comboEscala.getSelectedItem();
                boolean desconocida = p != null && Double.isNaN(p.margen());
                double vmax = desconocida ? VMAX_NOMINAL : numero(txtVmax, "Velocidad máxima");
                if (vmax <= 0) throw new IllegalArgumentException("La velocidad máxima debe ser positiva.");
                a.addAll(List.of("--velocidad-max", texto(vmax)));
                if (!libre(librePlegado)) a.addAll(List.of("--plegado", texto(numero(txtPlegado, "Plegado"))));
                a.addAll(argumentosEscala(ESCALA_DESCONOCIDA_VMAX));
            }
        } else {
            a.addAll(argumentosEscala(ESCALA_DESCONOCIDA_ARCHIVO));
        }
        if (!referenciaPorCalibracion) {
            if (libre(libreReferencia)) a.add("--referencia-is-libre");
            else a.addAll(List.of("--referencia-is", texto(numero(txtReferencia, "Referencia del IS"))));
        }
        if (!libre(libreAnchura)) {
            double anchura = numero(txtAnchura, "Anchura mínima");
            if (anchura <= 0) throw new IllegalArgumentException("La anchura mínima debe ser positiva.");
            a.addAll(List.of("--anchura-min", texto(anchura)));
        }
        if (!libre(librePendiente)) a.addAll(List.of("--pendiente", texto(numero(txtPendiente, "Pendiente"))));
        if (libre(libreTemperatura)) {
            a.add("--temperatura-libre");
        } else {
            double t = numero(txtTemperatura, "Temperatura");
            if (t <= 0) throw new IllegalArgumentException("La temperatura debe ser positiva (en kelvin).");
            a.addAll(List.of("--temperatura", texto(t)));
        }
        String formula = getFormula();
        if (!formula.isEmpty()) {
            Set<String> desconocidos = new java.util.TreeSet<>();
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("[A-Z][a-z]?").matcher(formula);
            boolean alguno = false;
            while (m.find()) {
                alguno = true;
                if (!ELEMENTOS.contains(m.group())) desconocidos.add(m.group());
            }
            if (!alguno || !desconocidos.isEmpty()) {
                throw new IllegalArgumentException("Fórmula química: no se reconocen los elementos"
                        + (desconocidos.isEmpty() ? "" : " " + String.join(", ", desconocidos))
                        + ". Escriba los símbolos con mayúscula inicial (Fe, O, C...).");
            }
            a.addAll(List.of("--formula", formula));
        }
        return a;
    }

    /** Isótopo resonante elegido (Fe57, Sn119...). */
    public String getIsotopo() {
        return (String) comboIsotopo.getSelectedItem();
    }

    /** Para actualizar lo que depende del isótopo (el texto del botón «Verificar»). */
    public void alCambiarIsotopo(Runnable r) {
        alCambiarIsotopo.add(r);
    }

    private boolean esHierro() {
        return "Fe57".equals(getIsotopo());
    }

    // Con otro isótopo, la calibración de α-Fe fija la escala pero no la referencia del IS (va
    // respecto al patrón de ese isótopo); las referencias y la anchura por defecto cambian
    private void cambiarIsotopo() {
        Referencia[] refs = esHierro() ? REFERENCIAS : REFERENCIAS_OTRAS;
        comboReferencia.setModel(new javax.swing.DefaultComboBoxModel<>(refs));
        txtReferencia.setText("0.000");
        lblReferenciaNota.setText(esHierro() ? "" : "<html><small>IS respecto al patrón del isótopo. Con calibración de "
                + "α-Fe, el cero es el del α-Fe medido con la fuente de ⁵⁷Co: indique el desplazamiento o déjelo libre."
                + "</small></html>");
        if ("Sn119".equals(getIsotopo())) txtAnchura.setText("0.65");
        else if (esHierro()) txtAnchura.setText("0.20");
        actualizar();
        alCambiarIsotopo.forEach(Runnable::run);
    }

    /** Fórmula química o elementos de la muestra que escribió el usuario (vacía si ninguna). */
    public String getFormula() {
        return txtFormula.getText().trim();
    }

    // Intervalo de k según la precisión elegida
    private List<String> argumentosEscala(double[] desconocida) {
        Precision p = (Precision) comboEscala.getSelectedItem();
        if (p == null || p.margen() == 0.0) return List.of();
        double min = Double.isNaN(p.margen()) ? desconocida[0] : 1 - p.margen();
        double max = Double.isNaN(p.margen()) ? desconocida[1] : 1 + p.margen();
        return List.of("--escala-min", texto(min), "--escala-max", texto(max));
    }

    /** Lo que ajustó el motor, para mostrarlo junto al dato: anchura de las líneas del α-Fe de calibración. */
    public void setAnchuraCalibracion(String anchura) {
        lblAnchuraCal.setText(anchura == null ? " " : "<html><small>α-Fe de calibración: Γ = " + anchura + " mm/s</small></html>");
    }

    /** Descripción corta de la calibración elegida. */
    public String descripcionCalibracion() {
        if (!porCanal) {
            Precision p = (Precision) comboEscala.getSelectedItem();
            return "velocidad del archivo" + (p == null || p.margen() == 0.0 ? "" : ", escala " + p);
        }
        if (calAlfaFe.isSelected()) return "α-Fe " + (archivoAlfaFe == null ? "" : archivoAlfaFe.getName());
        if (calRecoil.isSelected()) return "Recoil " + (archivoRecoil == null ? "" : archivoRecoil.getName());
        Precision p = (Precision) comboEscala.getSelectedItem();
        if (p != null && Double.isNaN(p.margen())) return "sin calibración, velocidad máxima desconocida";
        return "velocidad máxima " + txtVmax.getText() + " mm/s, " + p;
    }

    private boolean libre(JCheckBox c) {
        return c.isSelected();
    }

    private void actualizar() {
        boolean porCalibracion = esHierro() && porCanal && (calAlfaFe.isSelected() || calRecoil.isSelected());
        lblReferenciaNota.setVisible(!esHierro());
        lblReferenciaCal.setVisible(porCalibracion);
        comboReferencia.setVisible(!porCalibracion);
        txtReferencia.getParent().setVisible(!porCalibracion);
        Referencia r = (Referencia) comboReferencia.getSelectedItem();
        boolean otra = r != null && Double.isNaN(r.valor());
        comboReferencia.setEnabled(!libreReferencia.isSelected());
        txtReferencia.setEnabled(!libreReferencia.isSelected() && otra);
        if (porCanal) {
            botonAlfaFe.setEnabled(calAlfaFe.isSelected());
            botonRecoil.setEnabled(calRecoil.isSelected());
            Precision p = (Precision) comboEscala.getSelectedItem();
            txtVmax.setEnabled(calVmax.isSelected() && !(p != null && Double.isNaN(p.margen())));
            comboEscala.setEnabled(calVmax.isSelected());
            libreLigado(librePlegado, txtPlegado);
            librePlegado.setEnabled(calVmax.isSelected());
            txtPlegado.setEnabled(calVmax.isSelected() && !librePlegado.isSelected());
        }
        revalidate();
    }

    private boolean elegirAlfaFe() {
        File f = elegir("Espectro de α-Fe por canal (calibración)", archivoAlfaFe,
                new FileNameExtensionFilter("Espectros (*.txt)", "txt"));
        if (f == null) return false;
        archivoAlfaFe = f;
        lblAlfaFe.setText(f.getName());
        lblAlfaFe.setToolTipText(f.getAbsolutePath());
        return true;
    }

    private boolean elegirRecoil() {
        File f = elegir("Calibración de Recoil", archivoRecoil, new FileNameExtensionFilter("Calibración de Recoil (*.cal)", "cal"));
        if (f == null) return false;
        archivoRecoil = f;
        lblRecoil.setText(f.getName());
        lblRecoil.setToolTipText(f.getAbsolutePath());
        return true;
    }

    private File elegir(String tituloDialogo, File actual, FileNameExtensionFilter filtro) {
        JFileChooser selector = new JFileChooser(actual != null ? actual.getParentFile() : carpeta);
        selector.setDialogTitle(tituloDialogo);
        selector.setFileFilter(filtro);
        if (actual != null) selector.setSelectedFile(actual);
        return selector.showOpenDialog(this) == JFileChooser.APPROVE_OPTION ? selector.getSelectedFile() : null;
    }

    private void libreLigado(JCheckBox libre, JTextField campo) {
        campo.setEnabled(!libre.isSelected());
        if (libre.getActionListeners().length == 0) {
            libre.addActionListener(e -> {
                campo.setEnabled(!libre.isSelected());
                actualizar();
            });
        }
    }

    private static double numero(JTextField campo, String nombre) {
        try {
            return Double.parseDouble(campo.getText().trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(nombre + ": «" + campo.getText() + "» no es un número.");
        }
    }

    private static String texto(double valor) {
        return String.format(Locale.ROOT, "%.6g", valor);
    }

    private static JTextField campo(String valor) {
        JTextField t = new JTextField(valor, 5);
        t.setHorizontalAlignment(JTextField.RIGHT);
        return t;
    }

    private void titulo(GridBagConstraints g, String texto) {
        JLabel l = new JLabel(texto);
        l.setFont(l.getFont().deriveFont(java.awt.Font.BOLD));
        Insets antes = g.insets;
        g.insets = new Insets(g.gridy == 0 ? 0 : 10, 0, 2, 0);
        fila(g, l);
        g.insets = antes;
    }

    private void nota(GridBagConstraints g, String texto) {
        fila(g, new JLabel("<html><div style='width:200px'><small>" + texto + "</small></div></html>"));
    }

    private void fila(GridBagConstraints g, Component c) {
        add(c, g);
        g.gridy++;
    }

    private static JPanel sangria(Component... componentes) {
        JPanel p = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
        p.setBorder(BorderFactory.createEmptyBorder(0, 18, 0, 0));
        for (Component c : componentes) p.add(c);
        return p;
    }
}
