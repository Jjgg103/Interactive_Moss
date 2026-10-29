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
 * Datos experimentales de un espectro cargado, para la calibración: el isótopo, la calibración de
 * velocidad y la fórmula química de la muestra. La escala de velocidad puede ser aproximada o
 * desconocida: el motor la ajusta en cada hipótesis, pero entonces solo se pueden confirmar
 * materiales si el espectro tiene datos de sobra (varios componentes), y la fórmula química de la
 * muestra ayuda a descartar candidatos.
 *
 * La referencia del IS no se pide al principio (se toma la del α-Fe o la del patrón del isótopo):
 * aparece tras calibrar, con la que se usó, y se puede cambiar para volver a calibrar. La anchura
 * de las líneas y la pendiente de la línea base se ajustan siempre, y la temperatura de la medida
 * es la ambiente (en el editor de componentes, «Mod Physic», se puede cambiar).
 *
 * Tras calibrar aparece también «Añadir componente»: una componente que no estaba en el ajuste
 * pasa al espectro calibrado y se edita en el editor de componentes.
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
    private final JLabel lblReferenciaUsada = new JLabel();
    private final JLabel lblReferenciaCambiar = new JLabel("<html><small>Si la cambia, vuelva a calibrar.</small></html>");
    // La referencia del IS: oculta hasta la primera calibración
    private final JPanel panelReferencia = new JPanel(new GridBagLayout());

    private final JTextField txtFormula = new JTextField(14);

    /** Lo que hace «Añadir al espectro»: tipo del motor (singlete, doblete_dist...), IS, QS o 2ε y campo. */
    public interface AnadirComponente {
        void anadir(String tipo, double is, double qs, double campo);
    }
    private record TipoComponente(String nombre, String clave) {
        @Override public String toString() { return nombre; }
    }
    private static final TipoComponente[] TIPOS = {
        new TipoComponente("Singlete", "singlete"),
        new TipoComponente("Doblete", "doblete"),
        new TipoComponente("Sextete", "sextete"),
        new TipoComponente("Doblete (distribución de QS)", "doblete_dist"),
        new TipoComponente("Sextete (distribución de campo)", "sextete_dist"),
    };
    private final JComboBox<TipoComponente> comboTipo = new JComboBox<>(TIPOS);
    private final JTextField txtIsNueva = campo("0.300");
    private final JTextField txtQsNueva = campo("0.700");
    private final JTextField txtCampoNueva = campo("33.0");
    private final JLabel lblQsNueva = new JLabel("QS");
    private final JLabel lblCampoNueva = new JLabel("B");
    private final JButton botonAnadirComp = new JButton("Añadir al espectro");
    private final JLabel lblAnadirEspera = new JLabel("<html><small>Disponible cuando el editor de componentes "
            + "tenga el candidato refinado con Nexus.</small></html>");
    // Oculto hasta la primera calibración, como la referencia del IS
    private final JPanel panelAnadir = new JPanel(new GridBagLayout());
    private AnadirComponente alAnadir = (t, i, q, c) -> { };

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

        // ---- Referencia del IS (en su propio panel, que aparece tras calibrar)
        GridBagConstraints gr = (GridBagConstraints) g.clone();
        gr.gridy = 0;
        gr.insets = new Insets(2, 0, 2, 0);
        titulo(panelReferencia, gr, "Referencia del IS");
        fila(panelReferencia, gr, lblReferenciaUsada);
        fila(panelReferencia, gr, lblReferenciaCal);
        fila(panelReferencia, gr, lblReferenciaNota);
        fila(panelReferencia, gr, comboReferencia);
        fila(panelReferencia, gr, sangria(txtReferencia, new JLabel("mm/s"), libreReferencia));
        fila(panelReferencia, gr, lblReferenciaCambiar);
        panelReferencia.setVisible(false);
        fila(g, panelReferencia);
        libreReferencia.setToolTipText("Busca el desplazamiento común de todos los IS que mejor encaja con la biblioteca");
        comboReferencia.addActionListener(e -> {
            Referencia r = (Referencia) comboReferencia.getSelectedItem();
            if (r != null && !Double.isNaN(r.valor())) txtReferencia.setText(String.format(Locale.ROOT, "%.3f", r.valor()));
            actualizar();
        });
        libreReferencia.addActionListener(e -> actualizar());

        // ---- Muestra
        titulo(g, "Muestra");
        fila(g, new JLabel("Fórmula química o elementos"));
        fila(g, sangria(txtFormula));
        nota(g, "Opcional, p. ej. «Fe2O3» o «Fe, O, C». Descarta los materiales con elementos que la "
                + "muestra no tiene. Muy útil sin calibración.");

        // ---- Añadir componente (en su propio panel, que aparece tras calibrar)
        GridBagConstraints ga = (GridBagConstraints) g.clone();
        ga.gridy = 0;
        ga.insets = new Insets(2, 0, 2, 0);
        titulo(panelAnadir, ga, "Añadir componente");
        nota(panelAnadir, ga, "Una componente que no está en el ajuste. Va en una fase propia (material genérico) "
                + "y se edita en el panel de la derecha.");
        fila(panelAnadir, ga, sangria(comboTipo));
        fila(panelAnadir, ga, sangria(etiqueta("IS"), txtIsNueva, new JLabel("mm/s")));
        fila(panelAnadir, ga, sangria(lblQsNueva, txtQsNueva, new JLabel("mm/s")));
        fila(panelAnadir, ga, sangria(lblCampoNueva, txtCampoNueva, new JLabel("T")));
        fila(panelAnadir, ga, sangria(botonAnadirComp));
        fila(panelAnadir, ga, lblAnadirEspera);
        lblQsNueva.setPreferredSize(etiqueta("IS").getPreferredSize());
        lblCampoNueva.setPreferredSize(etiqueta("IS").getPreferredSize());
        txtIsNueva.setToolTipText("Desplazamiento isomérico en la escala calibrada (respecto a la referencia del IS)");
        txtQsNueva.setToolTipText("Desdoblamiento cuadrupolar (en el sextete, 2ε)");
        txtCampoNueva.setToolTipText("Campo hiperfino");
        botonAnadirComp.setToolTipText("Añade la componente al espectro calibrado y la elige en el editor de componentes");
        comboTipo.addActionListener(e -> actualizarAnadir());
        botonAnadirComp.addActionListener(e -> anadirComponente());
        panelAnadir.setVisible(false);
        fila(g, panelAnadir);
        actualizarAnadir();

        // Relleno para que todo quede arriba
        g.weighty = 1;
        add(new JLabel(), g);
        actualizar();
    }

    /**
     * Argumentos del motor para "verificar" (calibrar). Si falta un archivo de calibración lo pide; lanza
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

    /** Para actualizar lo que depende del isótopo (el texto del botón «Calibrar»). */
    public void alCambiarIsotopo(Runnable r) {
        alCambiarIsotopo.add(r);
    }

    private boolean esHierro() {
        return "Fe57".equals(getIsotopo());
    }

    // Con otro isótopo, la calibración de α-Fe fija la escala pero no la referencia del IS (va
    // respecto al patrón de ese isótopo); las referencias cambian
    private void cambiarIsotopo() {
        Referencia[] refs = esHierro() ? REFERENCIAS : REFERENCIAS_OTRAS;
        comboReferencia.setModel(new javax.swing.DefaultComboBoxModel<>(refs));
        txtReferencia.setText("0.000");
        lblReferenciaNota.setText(esHierro() ? "" : "<html><small>IS respecto al patrón del isótopo. Con calibración de "
                + "α-Fe, el cero es el del α-Fe medido con la fuente de ⁵⁷Co: indique el desplazamiento o déjelo libre."
                + "</small></html>");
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

    /**
     * Tras calibrar: muestra la referencia del IS, con la que se usó (o la que ajustó el candidato
     * elegido si era libre), para poder cambiarla y volver a calibrar.
     */
    public void mostrarReferencia(String usada) {
        lblReferenciaUsada.setText("<html><div style='width:200px'><small>" + usada + "</small></div></html>");
        panelReferencia.setVisible(true);
        revalidate();
    }

    /** Lo que se hace al pulsar «Añadir al espectro». */
    public void alAnadirComponente(AnadirComponente a) {
        alAnadir = a;
    }

    /**
     * Muestra «Añadir componente» (tras calibrar); se puede usar si el editor de componentes tiene
     * un modelo cargado.
     */
    public void habilitarAnadir(boolean disponible) {
        panelAnadir.setVisible(true);
        botonAnadirComp.setEnabled(disponible);
        lblAnadirEspera.setVisible(!disponible);
        revalidate();
    }

    // Los campos que usa el tipo elegido: QS en dobletes y sextetes (2ε), campo en sextetes
    private void actualizarAnadir() {
        String tipo = ((TipoComponente) comboTipo.getSelectedItem()).clave();
        boolean sextete = tipo.startsWith("sextete");
        lblQsNueva.setText(sextete ? "2ε" : "QS");
        txtQsNueva.getParent().setVisible(!tipo.equals("singlete"));
        txtCampoNueva.getParent().setVisible(sextete);
        if (sextete && txtQsNueva.getText().trim().equals("0.700")) txtQsNueva.setText("0.000");
        else if (!sextete && txtQsNueva.getText().trim().equals("0.000")) txtQsNueva.setText("0.700");
        revalidate();
    }

    private void anadirComponente() {
        String tipo = ((TipoComponente) comboTipo.getSelectedItem()).clave();
        try {
            double is = numero(txtIsNueva, "IS");
            double qs = tipo.equals("singlete") ? 0.0 : numero(txtQsNueva, tipo.startsWith("sextete") ? "2ε" : "QS");
            double campo = tipo.startsWith("sextete") ? numero(txtCampoNueva, "Campo") : 0.0;
            if (tipo.startsWith("sextete") && campo <= 0) throw new IllegalArgumentException("El campo debe ser positivo.");
            alAnadir.anadir(tipo, is, qs, campo);
        } catch (IllegalArgumentException ex) {
            javax.swing.JOptionPane.showMessageDialog(this, ex.getMessage(), "Añadir componente",
                    javax.swing.JOptionPane.WARNING_MESSAGE);
        }
    }

    private static JLabel etiqueta(String texto) {
        JLabel l = new JLabel(texto);
        l.setPreferredSize(new java.awt.Dimension(22, l.getPreferredSize().height));
        return l;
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
        lblReferenciaCambiar.setVisible(!porCalibracion);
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
        titulo(this, g, texto);
    }

    private static void titulo(JPanel panel, GridBagConstraints g, String texto) {
        JLabel l = new JLabel(texto);
        l.setFont(l.getFont().deriveFont(java.awt.Font.BOLD));
        Insets antes = g.insets;
        g.insets = new Insets(g.gridy == 0 && panel instanceof PanelDatosExperimentales ? 0 : 10, 0, 2, 0);
        fila(panel, g, l);
        g.insets = antes;
    }

    private void nota(GridBagConstraints g, String texto) {
        nota(this, g, texto);
    }

    private static void nota(JPanel panel, GridBagConstraints g, String texto) {
        fila(panel, g, new JLabel("<html><div style='width:200px'><small>" + texto + "</small></div></html>"));
    }

    private void fila(GridBagConstraints g, Component c) {
        fila(this, g, c);
    }

    private static void fila(JPanel panel, GridBagConstraints g, Component c) {
        panel.add(c, g);
        g.gridy++;
    }

    private static JPanel sangria(Component... componentes) {
        JPanel p = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
        p.setBorder(BorderFactory.createEmptyBorder(0, 18, 0, 0));
        for (Component c : componentes) p.add(c);
        return p;
    }
}
