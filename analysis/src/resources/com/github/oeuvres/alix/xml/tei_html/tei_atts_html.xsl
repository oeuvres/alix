<?xml version="1.0" encoding="UTF-8"?>
<!--
  Part of Teinte https://github.com/oeuvres/teinte
  BSD-3-Clause https://opensource.org/licenses/BSD-3-Clause
  Shared TEI to HTML attribute policy.
-->
<xsl:stylesheet version="1.0"
  xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
  xmlns:tei="http://www.tei-c.org/ns/1.0"
  xmlns="http://www.w3.org/1999/xhtml"
  exclude-result-prefixes="tei">

  <!-- Emit global HTML attributes once, before rendering children.
       Explicit id/style replace the defaults; class adds to rend.
       noindex excludes a whole rendered subtree, not its visibility. -->
  <xsl:template name="atts">
    <xsl:param name="rend" select="@rend"/>
    <xsl:param name="class"/>
    <xsl:param name="id">
      <xsl:choose>
        <xsl:when test="@xml:id">
          <xsl:value-of select="@xml:id"/>
        </xsl:when>
        <xsl:when test="parent::tei:text or @ana">
          <xsl:call-template name="id"/>
        </xsl:when>
      </xsl:choose>
    </xsl:param>
    <xsl:param name="style" select="@style"/>
    <xsl:param name="noindex" select="false()"/>
    <xsl:param name="minimal" select="false()"/>
    <xsl:variable name="ana" select="concat(' ', normalize-space(@ana), ' ')"/>

    <xsl:if test="normalize-space($id) != ''">
      <xsl:attribute name="id"><xsl:value-of select="$id"/></xsl:attribute>
    </xsl:if>
    <xsl:call-template name="class">
      <xsl:with-param name="rend" select="$rend"/>
      <xsl:with-param name="class" select="$class"/>
      <xsl:with-param name="minimal" select="$minimal"/>
    </xsl:call-template>
    <xsl:if test="normalize-space($style) != ''">
      <xsl:attribute name="style"><xsl:value-of select="$style"/></xsl:attribute>
    </xsl:if>
    <!-- Formulas, bibliographical references and speaker labels are visible, but not indexed. -->
    <xsl:if test="
      $noindex
      or self::tei:formula
      or self::tei:bibl
      or self::tei:speaker
      or contains($ana, ' #noindex ')
      or contains($ana, ' noindex ')
    ">
      <xsl:attribute name="data-noindex"/>
    </xsl:if>
    <xsl:apply-templates select="@*[not($minimal and local-name() = 'type' and (. = 'ordinal' or . = 'century'))]" mode="html-attributes"/>
  </xsl:template>

  <!-- Build CSS classes in one place. For normalized data elements (minimal),
       the first class is always the exact, case-sensitive TEI local name.
       Further classes carry explicit source type and rendering information.
       The tokenizer may use the first class to assign UPOS; other classes
       remain available to CSS and downstream analysis. -->
  <xsl:template name="class">
    <xsl:param name="rend" select="@rend"/>
    <xsl:param name="class"/>
    <xsl:param name="minimal" select="false()"/>
    <xsl:variable name="name" select="local-name()"/>
    <xsl:variable name="value">
      <xsl:if test="$minimal"><xsl:value-of select="concat($name, ' ')"/></xsl:if>
      <xsl:value-of select="concat($class, ' ', $rend, ' ')"/>
      <xsl:if test="not($minimal) and not(contains(' abbr add code del emph hi q ref row seg ', concat(' ', $name, ' ')))">
        <xsl:value-of select="$name"/>
      </xsl:if>
      <xsl:value-of select="concat(' ', @type)"/>
      <xsl:value-of select="concat(' ', @subtype, ' ', @role)"/>
      <xsl:if test="@ana != ''"> ana</xsl:if>
      <xsl:value-of select="concat(' ', @ana, ' ', @evidence, ' ', @place)"/>
      <xsl:if test="self::tei:note and @place">
        <xsl:value-of select="concat(' ', @place, 'note')"/>
      </xsl:if>
      <xsl:value-of select="concat(' ', @xml:lang, ' ', translate(@rendition, '#', ''))"/>
    </xsl:variable>
    <xsl:if test="normalize-space($value) != ''">
      <xsl:attribute name="class"><xsl:value-of select="normalize-space($value)"/></xsl:attribute>
    </xsl:if>
  </xsl:template>

  <!-- Resolve a link only when the caller emits an HTML anchor.
       For a TEI list of targets use the first target; retain existing local
       anchor and split-document resolution through the common href template. -->
  <xsl:template name="linking">
    <xsl:param name="path">
      <xsl:choose>
        <xsl:when test="@target"><xsl:value-of select="@target"/></xsl:when>
        <xsl:when test="@ref"><xsl:value-of select="@ref"/></xsl:when>
        <xsl:otherwise><xsl:value-of select="@lemmaRef"/></xsl:otherwise>
      </xsl:choose>
    </xsl:param>
    <xsl:variable name="target" select="substring-before(concat(normalize-space($path), ' '), ' ')"/>
    <xsl:variable name="local" select="key('id', $target) | key('id', substring($target, 2))[starts-with($target, '#')]"/>
    <xsl:variable name="href">
      <xsl:choose>
        <xsl:when test="$local">
          <xsl:for-each select="$local[1]"><xsl:call-template name="href"/></xsl:for-each>
        </xsl:when>
        <xsl:otherwise><xsl:value-of select="$target"/></xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <xsl:if test="$href != ''">
      <xsl:attribute name="href"><xsl:value-of select="$href"/></xsl:attribute>
    </xsl:if>
  </xsl:template>

  <!-- Ignore all source attributes unless the HTML mapping is explicit. -->
  <xsl:template match="@*" mode="html-attributes"/>

  <!-- Preserve document language, including on inline foreign text. -->
  <xsl:template match="@xml:lang" mode="html-attributes">
    <xsl:attribute name="lang"><xsl:value-of select="."/></xsl:attribute>
  </xsl:template>

  <!-- Preserve the base URI used to resolve relative resources. -->
  <xsl:template match="@xml:base" mode="html-attributes">
    <xsl:copy-of select="."/>
  </xsl:template>

  <!-- Keep the existing semantic type attribute independently of CSS. -->
  <xsl:template match="@type" mode="html-attributes">
    <xsl:attribute name="data-tei-type"><xsl:value-of select="normalize-space(.)"/></xsl:attribute>
  </xsl:template>

  <!-- Preserve analytical keys and distinguish snippet exclusion from indexing. -->
  <xsl:template match="@ana" mode="html-attributes">
    <xsl:variable name="ana" select="concat(' ', normalize-space(.), ' ')"/>
    <xsl:if test="contains($ana, ' nosnippet ') or contains($ana, ' #nosnippet ')">
      <xsl:attribute name="data-nosnippet"/>
    </xsl:if>
    <xsl:if test="normalize-space(.) != '' and not(normalize-space(.) = 'noindex' or normalize-space(.) = '#noindex' or normalize-space(.) = 'nosnippet' or normalize-space(.) = '#nosnippet')">
      <xsl:attribute name="data-key"><xsl:value-of select="."/></xsl:attribute>
    </xsl:if>
  </xsl:template>
</xsl:stylesheet>
