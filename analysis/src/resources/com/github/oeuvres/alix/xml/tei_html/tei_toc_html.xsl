<?xml version="1.0" encoding="UTF-8"?>
<!--
Produce a table of contents from section structure

Part of Teinte https://github.com/oeuvres/teinte
BSD-3-Clause https://opensource.org/licenses/BSD-3-Clause
© 2019 Frederic.Glorieux@fictif.org & Opteos & LABEX OBVIL
© 2013 Frederic.Glorieux@fictif.org & LABEX OBVIL
© 2012 Frederic.Glorieux@fictif.org 
© 2010 Frederic.Glorieux@fictif.org & École nationale des chartes
© 2007 Frederic.Glorieux@fictif.org
© 2005 ajlsm.com et Cybertheses

-->
<xsl:transform version="1.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
  xmlns="http://www.w3.org/1999/xhtml" xmlns:tei="http://www.tei-c.org/ns/1.0"
  exclude-result-prefixes="tei">
  <xsl:import href="../tei_common.xsl"/>

  <!-- ========================================================
       01. Public table of contents entry points
       ======================================================== -->

  <!-- Generate a relative tree for the current section. -->
  <xsl:template name="tocrel">
    <xsl:variable name="html">
      <xsl:apply-templates select="*" mode="li"/>
    </xsl:variable>
    <xsl:if test="$html != ''">
      <ol class="tree">
        <xsl:copy-of select="$html"/>
      </ol>
    </xsl:if>
  </xsl:template>

  <!-- Generate the complete table of contents in document order. -->
  <xsl:template name="toc">
    <xsl:param name="class">tree</xsl:param>
    <xsl:variable name="html">
      <xsl:apply-templates select="/*/tei:text/*[
        self::tei:front or self::tei:body or self::tei:group or self::tei:back
      ]" mode="li"/>
    </xsl:variable>
    <xsl:if test="$html != ''">
      <ol>
        <xsl:if test="$class != ''">
          <xsl:attribute name="class"><xsl:value-of select="$class"/></xsl:attribute>
        </xsl:if>
        <xsl:copy-of select="$html"/>
      </ol>
    </xsl:if>
  </xsl:template>

  <!-- Generate a local tree around the current section. Compute its file once. -->
  <xsl:template name="toclocal">
    <xsl:variable name="local-filename">
      <xsl:call-template name="filename"/>
    </xsl:variable>
    <xsl:variable name="html">
      <xsl:apply-templates select="/*/tei:text/*[
        self::tei:front or self::tei:body or self::tei:group or self::tei:back
      ]/*" mode="toclocal">
        <xsl:with-param name="localid" select="generate-id()"/>
        <xsl:with-param name="local-filename" select="$local-filename"/>
      </xsl:apply-templates>
    </xsl:variable>
    <xsl:if test="$html != ''">
      <ol>
        <xsl:copy-of select="$html"/>
      </ol>
    </xsl:if>
  </xsl:template>

  <!-- ========================================================
       02. Split-document navigation
       ======================================================== -->

  <!-- Ignore non-section elements in split navigation. -->
  <xsl:template match="node()" mode="tocsplit"/>

  <!-- Render a split section as a link or a collapsible branch. -->
  <xsl:template match="tei:div" mode="tocsplit">
    <xsl:choose>
      <xsl:when test="descendant::*[key('split', generate-id())]">
        <details>
          <summary>
            <xsl:choose>
              <xsl:when test="key('split', generate-id())">
                <xsl:attribute name="class">link</xsl:attribute>
                <xsl:call-template name="a"/>
              </xsl:when>
              <xsl:otherwise>
                <xsl:call-template name="title"/>
              </xsl:otherwise>
            </xsl:choose>
          </summary>
          <xsl:apply-templates select="*" mode="tocsplit"/>
        </details>
      </xsl:when>
      <xsl:otherwise>
        <div>
          <xsl:choose>
            <xsl:when test="key('split', generate-id())">
              <xsl:call-template name="a"/>
            </xsl:when>
            <xsl:otherwise>
              <xsl:call-template name="title"/>
            </xsl:otherwise>
          </xsl:choose>
        </div>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  
  <!-- Resolve the file containing a section; the extension is included. -->
  <xsl:template name="filename">
    <xsl:choose>
      <!-- A split section or a container of split sections. -->
      <xsl:when test="descendant-or-self::*[key('split', generate-id())]">
        <xsl:call-template name="id"/>
        <xsl:value-of select="$_ext"/>
      </xsl:when>
      <!-- A descendant shares the nearest split ancestor’s file. -->
      <xsl:when test="ancestor::*[key('split', generate-id())]">
        <xsl:for-each select="ancestor::*[key('split', generate-id())][1]">
          <xsl:call-template name="id"/>
          <xsl:value-of select="$_ext"/>
        </xsl:for-each>
      </xsl:when>
      <xsl:otherwise/>
    </xsl:choose>
  </xsl:template>

  <!-- Stop traversal outside recognized structural elements. -->
  <xsl:template match="node()" mode="toclocal"/>

  <!-- Traverse containers without adding another navigation level. -->
  <xsl:template match="tei:front | tei:body | tei:back | tei:group" mode="toclocal">
    <xsl:param name="localid"/>
    <xsl:param name="local-filename"/>
    <xsl:apply-templates select="*" mode="toclocal">
      <xsl:with-param name="localid" select="$localid"/>
      <xsl:with-param name="local-filename" select="$local-filename"/>
    </xsl:apply-templates>
  </xsl:template>

  <!-- Render a local entry and expand only the current branch or split sections. -->
  <xsl:template match="tei:div | tei:div0 | tei:div1 | tei:div2 | tei:div3
    | tei:div4 | tei:div5 | tei:div6 | tei:div7
    | tei:group/tei:text | tei:castList | tei:titlePage[@xml:id]" mode="toclocal">
    <xsl:param name="localid"/>
    <xsl:param name="local-filename">
      <xsl:for-each select="//*[generate-id() = $localid]">
        <xsl:call-template name="filename"/>
      </xsl:for-each>
    </xsl:param>
    <xsl:variable name="current" select="generate-id() = $localid"/>
    <xsl:variable name="filename">
      <xsl:call-template name="filename"/>
    </xsl:variable>
    <xsl:variable name="slug">
      <xsl:choose>
        <xsl:when test="tei:head">
          <xsl:apply-templates select="tei:head[1]" mode="id"/>
        </xsl:when>
        <xsl:otherwise>
          <xsl:call-template name="id"/>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <xsl:variable name="children" select="tei:castList | tei:titlePage[@xml:id]
      | tei:div | tei:div0 | tei:div1 | tei:div2 | tei:div3
      | tei:div4 | tei:div5 | tei:div6 | tei:div7
      | tei:front | tei:body | tei:back | tei:group | tei:text"/>
    <li>
      <xsl:attribute name="class">
        <xsl:text>toc-item </xsl:text>
        <xsl:choose>
          <xsl:when test="$current">current</xsl:when>
          <xsl:when test="ancestor::*[generate-id() = $localid]">descendant</xsl:when>
          <xsl:when test="descendant::*[generate-id() = $localid]">ancestor</xsl:when>
          <xsl:otherwise>sibling</xsl:otherwise>
        </xsl:choose>
      </xsl:attribute>
      <xsl:choose>
        <!-- A structural container without its own content may be a label only. -->
        <xsl:when test="not(ancestor-or-self::*[key('split', generate-id())]) and not(tei:p | tei:list | tei:epigraph)">
          <div>
            <xsl:call-template name="title"/>
          </div>
        </xsl:when>
        <xsl:otherwise>
          <a>
            <xsl:if test="$current">
              <xsl:attribute name="aria-current">page</xsl:attribute>
            </xsl:if>
            <xsl:attribute name="href">
              <!-- entry not in the same file -->
              <xsl:if test="($localid != '') and ($filename != $local-filename)">
                <xsl:value-of select="$filename"/>
              </xsl:if>
              <xsl:text>#</xsl:text>
              <xsl:value-of select="$slug"/>
            </xsl:attribute>
            <xsl:call-template name="title"/>
          </a>
        </xsl:otherwise>
      </xsl:choose>

      <xsl:if test="$children and (
        descendant::*[key('split', generate-id())]
        or ancestor-or-self::*[generate-id() = $localid]
      )">
        <xsl:variable name="entries">
          <xsl:apply-templates select="$children" mode="toclocal">
            <xsl:with-param name="localid" select="$localid"/>
            <xsl:with-param name="local-filename" select="$local-filename"/>
          </xsl:apply-templates>
        </xsl:variable>
        <xsl:if test="$entries != ''">
          <ol><xsl:copy-of select="$entries"/></ol>
        </xsl:if>
      </xsl:if>
    </li>
  </xsl:template>


  <!-- Link the document metadata to the main text. -->
  <xsl:template name="toc-header">
    <header>
      <a>
        <xsl:attribute name="href">
          <xsl:for-each select="/*/tei:text">
            <xsl:call-template name="href"/>
          </xsl:for-each>
        </xsl:attribute>
        <xsl:if test="$byline">
          <xsl:copy-of select="$byline"/>
          <xsl:text> </xsl:text>
        </xsl:if>
        <xsl:if test="$docdate != ''">
          <span class="docDate">
            <xsl:text> (</xsl:text>
            <xsl:value-of select="$docdate"/>
            <xsl:text>)</xsl:text>
          </span>
        </xsl:if>
        <br/>
        <xsl:copy-of select="$doctitle"/>
      </a>
    </header>
  </xsl:template>

  <!-- ========================================================
       03. Navigation links
       ======================================================== -->

  <!-- Dispatch link rendering, using the element title unless supplied. -->
  <xsl:template name="a">
    <xsl:param name="title"/>
    <xsl:choose>
      <xsl:when test="$title != ''">
        <xsl:apply-templates select="." mode="a">
          <xsl:with-param name="title" select="$title"/>
        </xsl:apply-templates>
      </xsl:when>
      <xsl:otherwise>
        <xsl:apply-templates select="." mode="a"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Fall back to title content for elements without a link rule. -->
  <xsl:template match="node()" mode="a">
    <xsl:apply-templates select="." mode="title"/>
  </xsl:template>

  <!-- Link a page break using its source page number. -->
  <xsl:template match="tei:pb" mode="a">
    <a>
      <xsl:attribute name="href">
        <xsl:call-template name="href"/>
      </xsl:attribute>
      <xsl:variable name="n" select="normalize-space(translate(@n, '()[]{}', ''))"/>
      <xsl:value-of select="$n"/>
    </a>
  </xsl:template>
  <!-- Link a structural element using the common href and title policies. -->
  <xsl:template
    match="tei:body | tei:back | tei:front | tei:group | tei:text
    | tei:castList | tei:titlePage[@xml:id]
    | tei:div | tei:div0 | tei:div1 | tei:div2 | tei:div3
    | tei:div4 | tei:div5 | tei:div6 | tei:div7"
    mode="a">
    <xsl:param name="class"/>
    <xsl:param name="title">
      <xsl:call-template name="title"/>
    </xsl:param>
    <a>
      <xsl:attribute name="href">
        <xsl:call-template name="href"/>
      </xsl:attribute>
      <xsl:if test="$class != ''">
        <xsl:attribute name="class">
          <xsl:value-of select="$class"/>
        </xsl:attribute>
      </xsl:if>
      <xsl:copy-of select="$title"/>
      <!-- A group count is structural navigation metadata. -->
      <xsl:if test="self::tei:group">
        <xsl:text> </xsl:text>
        <small>
          <xsl:text>(</xsl:text>
          <xsl:value-of select="count(.//tei:text)"/>
          <xsl:text>)</xsl:text>
        </small>
      </xsl:if>
    </a>
  </xsl:template>
  <!-- Link an identified contributor using the short identifier. -->
  <xsl:template match="tei:principal" mode="a">
    <a class="resp">
      <xsl:attribute name="href">
        <xsl:call-template name="href"/>
      </xsl:attribute>
      <xsl:attribute name="title">
        <xsl:value-of select="normalize-space(.)"/>
      </xsl:attribute>
      <xsl:value-of select="@xml:id | @id"/>
    </a>
  </xsl:template>
  <!-- Link an identified name using its available name components. -->
  <xsl:template match="tei:name[@xml:id]" mode="a">
    <a href="#{@xml:id}">
      <xsl:variable name="text">
        <xsl:apply-templates select="text()"/>
      </xsl:variable>
      <xsl:choose>
        <xsl:when test="tei:addName|tei:forename|tei:surname">
          <xsl:apply-templates select="tei:addName|tei:forename|tei:surname"/>
        </xsl:when>
        <xsl:when test="normalize-space($text) != ''">
          <xsl:value-of select="normalize-space($text)"/>
        </xsl:when>
        <xsl:otherwise>
          <xsl:apply-templates/>
        </xsl:otherwise>
      </xsl:choose>
    </a>
  </xsl:template>


  <!-- ========================================================
       04. Complete and relative section trees (mode li)
       ======================================================== -->

  <!-- Ignore elements that are not navigation entries. -->
  <xsl:template match="node()" mode="li"/>

  <!-- Render a cast list or title page as a leaf entry. -->
  <xsl:template match="tei:castList | tei:titlePage[@xml:id]" mode="li">
    <li class="toc-item">
      <xsl:call-template name="a"/>
    </li>
  </xsl:template>

  <!-- Flatten front, body and back containers while retaining their section trees. -->
  <xsl:template match="tei:back | tei:body | tei:front" mode="li">
    <xsl:param name="class">tree</xsl:param>
    <xsl:param name="less" select="0"/>
    <xsl:param name="depth"/>
    <xsl:variable name="children" select="tei:group | tei:text | tei:div
      | tei:div0 | tei:div1 | tei:div2 | tei:div3 | tei:div4 | tei:div5 | tei:div6 | tei:div7"/>
    <xsl:choose>
      <!-- A single leaf can inherit the container's title. Do not flatten a branch. -->
      <xsl:when test="count($children) = 1
        and not($children[
          tei:div or tei:group or tei:text
          or tei:div0 or tei:div1 or tei:div2 or tei:div3
          or tei:div4 or tei:div5 or tei:div6 or tei:div7
        ])">
        <li class="toc-item">
          <xsl:variable name="title"><xsl:call-template name="title"/></xsl:variable>
          <xsl:for-each select="$children">
            <xsl:choose>
              <xsl:when test="tei:head or @type = 'dedication'">
                <xsl:call-template name="a"/>
              </xsl:when>
              <xsl:otherwise>
                <xsl:call-template name="a">
                  <xsl:with-param name="title" select="$title"/>
                </xsl:call-template>
              </xsl:otherwise>
            </xsl:choose>
          </xsl:for-each>
        </li>
      </xsl:when>
      <xsl:when test="$children">
        <xsl:apply-templates select="$children" mode="li"/>
      </xsl:when>
      <!-- Preserve standalone front/back entries; body prose has no separate entry. -->
      <xsl:when test="self::tei:body"/>
      <xsl:when test="not(tei:castList)">
        <li class="toc-item"><xsl:call-template name="a"/></li>
      </xsl:when>
      <xsl:otherwise>
        <li class="toc-item has-children {local-name()}">
          <span><xsl:call-template name="title"/></span>
          <ol><xsl:apply-templates select="tei:castList | tei:titlePage[@xml:id]" mode="li"/></ol>
        </li>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Render a text within a group, including any actual section entries. -->
  <xsl:template match="tei:group/tei:text" mode="li">
    <xsl:variable name="entries">
      <xsl:apply-templates select="tei:front | tei:body | tei:group | tei:back" mode="li"/>
    </xsl:variable>
    <li>
      <xsl:attribute name="class">
        <xsl:text>toc-item</xsl:text>
        <xsl:if test="$entries != ''"> has-children</xsl:if>
      </xsl:attribute>
      <xsl:call-template name="a"/>
      <xsl:if test="$entries != ''">
        <ol><xsl:copy-of select="$entries"/></ol>
      </xsl:if>
    </li>
  </xsl:template>

  <!-- Render a section and its children. Depth controls the expansion class,
       not the inclusion of descendants. Retain less for existing callers. -->
  <xsl:template match="tei:div | tei:div0 | tei:div1 | tei:div2 | tei:div3
    | tei:div4 | tei:div5 | tei:div6 | tei:div7 | tei:group" mode="li">
    <xsl:param name="class"/>
    <xsl:param name="less" select="0"/>
    <xsl:param name="depth"/>
    <xsl:variable name="children" select="tei:back | tei:body | tei:front | tei:group | tei:text
      | tei:castList | tei:titlePage[@xml:id]
      | tei:div | tei:div0 | tei:div1 | tei:div2 | tei:div3
      | tei:div4 | tei:div5 | tei:div6 | tei:div7"/>
    <li>
      <xsl:attribute name="class">
        <xsl:text>toc-item</xsl:text>
        <xsl:if test="$children and not(number($depth) &lt; 2)"> has-children</xsl:if>
      </xsl:attribute>
      <xsl:call-template name="a"/>
      <xsl:if test="$children">
        <ol>
          <xsl:if test="$class != ''">
            <xsl:attribute name="class"><xsl:value-of select="$class"/></xsl:attribute>
          </xsl:if>
          <xsl:apply-templates select="$children" mode="li">
            <xsl:with-param name="depth" select="number($depth) - 1"/>
          </xsl:apply-templates>
        </ol>
      </xsl:if>
    </li>
  </xsl:template>

  <!-- Render the front matter navigation. -->
  <xsl:template name="toc-front">
    <xsl:for-each select="/*/tei:text/tei:front">
      <xsl:call-template name="paratoc"/>
    </xsl:for-each>
  </xsl:template>
  <!-- Render the back matter navigation. -->
  <xsl:template name="toc-back">
    <xsl:for-each select="/*/tei:text/tei:back">
      <xsl:call-template name="paratoc"/>
    </xsl:for-each>
  </xsl:template>
  <!-- Render a prose container or its nested sections. -->
  <xsl:template name="paratoc">
    <xsl:choose>
      <xsl:when
        test="tei:p | tei:l | tei:list | tei:argument | tei:table | tei:docTitle | tei:docAuthor">
        <xsl:call-template name="a"/>
      </xsl:when>
      <!-- Render the child divisions, not the enclosing front/back node. -->
      <xsl:when test="tei:div|tei:div1">
        <ol class="tree">
          <xsl:apply-templates select="tei:div | tei:div1" mode="li"/>
        </ol>
      </xsl:when>
    </xsl:choose>
  </xsl:template>
  <!-- ========================================================
       05. Bibliographical lines
       ======================================================== -->

  <!-- Render a short bibliographical reference from the header metadata. -->
  <xsl:template match="tei:fileDesc" mode="bibl">
    <xsl:for-each select="tei:titleStmt/tei:title | tei:titleStmt/tei:principal
      | tei:editionStmt/@n | tei:publicationStmt/tei:date
      | tei:seriesStmt | tei:publicationStmt/tei:idno">
      <xsl:if test="position() != 1">, </xsl:if>
      <xsl:choose>
        <xsl:when test="self::tei:title or self::tei:seriesStmt">
          <xsl:apply-templates select="." mode="bibl"/>
        </xsl:when>
        <xsl:when test="self::tei:idno">
          <xsl:apply-templates select="."/>
        </xsl:when>
        <xsl:otherwise><xsl:value-of select="."/></xsl:otherwise>
      </xsl:choose>
    </xsl:for-each>
  </xsl:template>
  <!-- Append series metadata, separated by commas. -->
  <xsl:template match="tei:seriesStmt" mode="bibl">
    <span class="seriesStmt">
      <xsl:text>(</xsl:text>
      <xsl:for-each select="*[not(@type='URI')]">
        <xsl:apply-templates select="."/>
        <xsl:if test="position() != last()">, </xsl:if>
      </xsl:for-each>
      <xsl:text>)</xsl:text>
    </span>
  </xsl:template>
  <!-- Render a bibliographical title in italics. -->
  <xsl:template match="tei:title" mode="bibl">
    <em class="title">
      <xsl:apply-templates/>
    </em>
  </xsl:template>

</xsl:transform>
